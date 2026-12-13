package com.etherscope.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Deduplicates BLE devices that rotate their randomized Resolvable Private Addresses (RPAs).
 * Computes a structural fingerprint from Company ID, Continuity subtype, Service UUIDs,
 * AD payload layout, TxPower, and spatial proximity to active targets.
 */
class DeviceFingerprinter(
    private val minSilenceForRotationMs: Long = 250L,
    private val maxInactivityWindowMs: Long = 180_000L
) {

    data class FingerprintSignature(
        val companyId: Int?,
        val continuitySubType: Int?,
        val ecosystem: EcosystemType,
        val serviceUuids: List<String>,
        val adTypesSequence: List<Int>,
        val manufacturerPayloadLength: Int,
        val txPowerDbm: Int?,
        val localName: String?
    ) {
        val isIdentifiable: Boolean
            get() = companyId != null || serviceUuids.isNotEmpty() || !localName.isNullOrBlank()

        fun similarityScore(other: FingerprintSignature): Float {
            if (!this.isIdentifiable || !other.isIdentifiable) return 0f
            if (this.ecosystem != other.ecosystem) return 0f
            if (this.companyId != other.companyId) return 0f
            if (this.continuitySubType != other.continuitySubType) return 0f
            if (this.serviceUuids != other.serviceUuids) return 0f
            if (!this.localName.isNullOrBlank() && !other.localName.isNullOrBlank() && this.localName != other.localName) {
                return 0f
            }

            // Payload length must match closely (Continuity/SwiftPair frames keep fixed or ±2B length across RPA rotations)
            val lenDiff = abs(this.manufacturerPayloadLength - other.manufacturerPayloadLength)
            if (lenDiff > 2) return 0f

            // TxPower must match within ±3 dBm if both frames report it
            if (this.txPowerDbm != null && other.txPowerDbm != null) {
                if (abs(this.txPowerDbm - other.txPowerDbm) > 3) return 0f
            }

            var score = 0.65f
            if (lenDiff == 0) score += 0.15f
            if (this.adTypesSequence == other.adTypesSequence) score += 0.10f
            if (this.txPowerDbm != null && this.txPowerDbm == other.txPowerDbm) score += 0.10f
            return score.coerceAtMost(1.0f)
        }
    }

    data class ResolutionResult(
        val canonicalId: String,
        val macRotated: Boolean,
        val previousAddresses: List<String>,
        val rotationCount: Int
    )

    private data class TrackedIdentity(
        val canonicalId: String,
        var currentMac: String,
        val previousMacs: MutableList<String> = mutableListOf(),
        var previousMacsSnapshot: List<String> = emptyList(),
        var signature: FingerprintSignature,
        var lastSeenMs: Long,
        var lastSignatureRefreshMs: Long,
        var rotationCount: Int = 0
    )

    private val macToCanonicalId = mutableMapOf<String, String>()
    private val identities = mutableMapOf<String, TrackedIdentity>()
    private var nextSequence = 1L

    fun buildSignature(frame: ParsedBleFrame): FingerprintSignature {
        return FingerprintSignature(
            companyId = frame.companyId,
            continuitySubType = frame.continuitySubType,
            ecosystem = frame.ecosystem,
            serviceUuids = frame.serviceUuids.sorted(),
            adTypesSequence = frame.adStructures.map { it.type },
            manufacturerPayloadLength = frame.manufacturerPayload?.size ?: 0,
            txPowerDbm = frame.txPowerDbm,
            localName = frame.localName
        )
    }

    /**
     * Resolves an incoming BLE MAC address to either an existing target ID (detecting MAC rotation)
     * or allocates a fresh canonical target ID.
     */
    @Synchronized
    fun resolveBleTarget(
        macAddress: String,
        frame: ParsedBleFrame,
        estimatedDistanceM: Float,
        observerPose: ObserverPose,
        activeTargets: Map<String, TargetState>,
        nowMs: Long
    ): ResolutionResult {
        return resolveBleTargetFast(
            macAddress = macAddress,
            frame = frame,
            estimatedDistanceM = estimatedDistanceM,
            nowMs = nowMs,
            spatialHintProvider = { canonicalId ->
                val t = activeTargets[canonicalId]
                if (t != null) {
                    hypot(t.estX - observerPose.x, t.estY - observerPose.y) to t.confidenceRadiusM
                } else {
                    null
                }
            }
        )
    }

    /**
     * Zero-allocation fast-path BLE target resolver:
     * - O(1) HashMap hit for known MACs without rebuilding signatures or snapshotting active targets;
     * - Lazy O(1) spatial hint lookup only when evaluating a potential RPA MAC rotation.
     */
    @Synchronized
    fun resolveBleTargetFast(
        macAddress: String,
        frame: ParsedBleFrame,
        estimatedDistanceM: Float,
        nowMs: Long,
        spatialHintProvider: (canonicalId: String) -> Pair<Float, Float>?
    ): ResolutionResult {
        val normalizedMac = macAddress.trim().uppercase()

        // 1. Direct MAC hit (99.9% of packets — zero signature/list allocations)
        val existingId = macToCanonicalId[normalizedMac]
        if (existingId != null) {
            val identity = identities[existingId]
            if (identity != null) {
                identity.lastSeenMs = nowMs
                if (nowMs - identity.lastSignatureRefreshMs >= 2_500L) {
                    identity.signature = buildSignature(frame)
                    identity.lastSignatureRefreshMs = nowMs
                }
                if (identity.currentMac != normalizedMac) {
                    if (identity.currentMac !in identity.previousMacs) {
                        identity.previousMacs.add(identity.currentMac)
                        identity.previousMacsSnapshot = identity.previousMacs.toList()
                    }
                    identity.currentMac = normalizedMac
                }
                return ResolutionResult(
                    canonicalId = existingId,
                    macRotated = identity.rotationCount > 0,
                    previousAddresses = identity.previousMacsSnapshot,
                    rotationCount = identity.rotationCount
                )
            }
        }

        val signature = buildSignature(frame)

        // 2. Check if this randomized MAC is a rotation of a recently active physical device
        val isRandomMac = VendorLookup.isBleRandomAddress(normalizedMac)
        if ((isRandomMac || signature.isIdentifiable) && signature.isIdentifiable) {
            var bestCandidate: TrackedIdentity? = null
            var bestCombinedScore = 0f

            for (candidate in identities.values) {
                if (candidate.currentMac == normalizedMac) continue
                val silenceMs = nowMs - candidate.lastSeenMs
                if (silenceMs < minSilenceForRotationMs || silenceMs > maxInactivityWindowMs) {
                    continue
                }

                val sigScore = signature.similarityScore(candidate.signature)
                if (sigScore < 0.70f) continue

                val spatialHint = spatialHintProvider(candidate.canonicalId)
                val spatialOk: Boolean
                val spatialBonus: Float
                if (spatialHint != null) {
                    val (candidateDistToUser, confRadiusM) = spatialHint
                    val distDiscrepancy = abs(candidateDistToUser - estimatedDistanceM)
                    val allowedGate = max(4.0f, confRadiusM * 1.75f)
                    spatialOk = distDiscrepancy <= allowedGate
                    spatialBonus = if (spatialOk) {
                        (1.0f - (distDiscrepancy / allowedGate)).coerceIn(0f, 1f) * 0.25f
                    } else {
                        0f
                    }
                } else {
                    spatialOk = true
                    spatialBonus = 0.1f
                }

                if (spatialOk) {
                    val combined = sigScore + spatialBonus
                    if (combined > bestCombinedScore) {
                        bestCombinedScore = combined
                        bestCandidate = candidate
                    }
                }
            }

            if (bestCandidate != null) {
                if (bestCandidate.currentMac !in bestCandidate.previousMacs) {
                    bestCandidate.previousMacs.add(bestCandidate.currentMac)
                    bestCandidate.previousMacsSnapshot = bestCandidate.previousMacs.toList()
                }
                bestCandidate.currentMac = normalizedMac
                bestCandidate.signature = signature
                bestCandidate.lastSeenMs = nowMs
                bestCandidate.lastSignatureRefreshMs = nowMs
                bestCandidate.rotationCount += 1
                macToCanonicalId[normalizedMac] = bestCandidate.canonicalId

                return ResolutionResult(
                    canonicalId = bestCandidate.canonicalId,
                    macRotated = true,
                    previousAddresses = bestCandidate.previousMacsSnapshot,
                    rotationCount = bestCandidate.rotationCount
                )
            }
        }

        // 3. Allocate a new canonical target
        val newId = "ble-${nextSequence++}-${normalizedMac.takeLast(5).replace(":", "")}"
        val tracked = TrackedIdentity(
            canonicalId = newId,
            currentMac = normalizedMac,
            signature = signature,
            lastSeenMs = nowMs,
            lastSignatureRefreshMs = nowMs
        )
        identities[newId] = tracked
        macToCanonicalId[normalizedMac] = newId

        return ResolutionResult(
            canonicalId = newId,
            macRotated = false,
            previousAddresses = emptyList(),
            rotationCount = 0
        )
    }

    @Synchronized
    fun clear() {
        macToCanonicalId.clear()
        identities.clear()
        nextSequence = 1L
    }
}
