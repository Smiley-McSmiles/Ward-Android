package org.ward.android.xmpp

import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin/BouncyCastle implementation of Ward PQ (PQXDH + SPQR), byte-for-byte
 * interoperable with `rust/ward_pq` (`urn:ward:pq:0`).
 */
object PqCrypto {
    const val MLKEM1024_EK_LEN = 1568
    const val MLKEM1024_CT_LEN = 1568
    const val MLKEM1024_SEED_LEN = 64

    const val SPQR_INTERVAL = 16
    const val MAX_SKIP = 1000
    const val MAX_SKIPPED_CACHE = 2000
    const val MAX_PAST_PQ_KEYS = 4
    const val MAX_SECONDARY_SESSIONS = 4
    const val MAX_PREV_PREKEYS = 5

    private const val ENV_VERSION: Byte = 0x01
    private const val FLAG_PQXDH = 0x01
    private const val FLAG_HAS_OPK = 0x02
    private const val FLAG_IS_PQOPK = 0x04
    private const val FLAG_HAS_SPQR_CT = 0x08
    private const val FLAG_HAS_NEXT_PQ_EK = 0x10
    private const val VALID_FLAGS_MASK =
        FLAG_PQXDH or FLAG_HAS_OPK or FLAG_IS_PQOPK or FLAG_HAS_SPQR_CT or FLAG_HAS_NEXT_PQ_EK

    private val rng = SecureRandom()
    private val b64Enc = Base64.getEncoder()
    private val b64Dec = Base64.getDecoder()

    fun b64Encode(b: ByteArray): String = b64Enc.encodeToString(b)
    fun b64Decode(s: String): ByteArray = b64Dec.decode(s.trim())
    fun b64DecodeExact(s: String, len: Int, label: String): ByteArray {
        val out = b64Decode(s)
        require(out.size == len) { "$label must be $len bytes, got ${out.size}" }
        return out
    }

    data class SpkRecord(val id: Long, val skB64: String, val pkB64: String, val sigB64: String)
    data class PqPrekeyRecord(val id: Long, val seedB64: String, val ekB64: String, val sigB64: String)
    data class OpkRecord(val id: Long, val skB64: String, val pkB64: String)

    data class IdentityState(
        val version: Int = 1,
        val deviceId: Long,
        val ownJid: String,
        val ikEdSkB64: String,
        val ikEdPkB64: String,
        val ikXSkB64: String,
        val ikXPkB64: String,
        val ikBindSigB64: String,
        val fingerprint: String,
        var spk: SpkRecord,
        val prevSpks: MutableList<SpkRecord> = mutableListOf(),
        var pqspk: PqPrekeyRecord,
        val prevPqspks: MutableList<PqPrekeyRecord> = mutableListOf(),
        val opks: MutableList<OpkRecord> = mutableListOf(),
        val pqopks: MutableList<PqPrekeyRecord> = mutableListOf(),
        var nextSpkId: Long = 2,
        var nextPqspkId: Long = 2,
        var nextOpkId: Long = 101,
        var nextPqopkId: Long = 101,
    )

    data class PublicOpk(val id: Long, val pkB64: String)
    data class PublicPqopk(val id: Long, val ekB64: String, val sigB64: String)
    data class PublicBundle(
        val deviceId: Long,
        val ikEdB64: String,
        val ikXB64: String,
        val ikBindSigB64: String,
        val fingerprint: String,
        val spkId: Long,
        val spkB64: String,
        val spksB64: String,
        val pqspkId: Long,
        val pqspkB64: String,
        val pqspksB64: String,
        val opks: List<PublicOpk>,
        val pqopks: List<PublicPqopk>,
    )

    data class PendingPqxdh(
        val ekAPkB64: String,
        val spkId: Long,
        val opkId: Long?,
        val pqKeyId: Long,
        val isPqopk: Boolean,
        val pqCtB64: String,
    )

    data class PqEpochSecret(val epochId: Long, val seedB64: String)
    data class CachedSpqrCt(val pqTargetId: Long, val pqCtB64: String)
    data class SkippedKeyEntry(val dhPubB64: String, val n: Long, val mkB64: String, val nonceB64: String)

    data class RatchetCoreState(
        var peerJid: String,
        var peerDeviceId: Long,
        val peerIkEdB64: String,
        val peerIkXB64: String,
        val peerFingerprint: String,
        var rkB64: String,
        var ckSB64: String?,
        var ckRB64: String?,
        var dhsSkB64: String,
        var dhsPkB64: String,
        var dhrB64: String?,
        var ns: Long = 0,
        var nr: Long = 0,
        var pn: Long = 0,
        var needsSendRatchet: Boolean = false,
        var pendingPqxdh: PendingPqxdh? = null,
        var initialPqxdhEkB64: String? = null,
        var ownPqEpochId: Long = 1,
        var ownPqSeedB64: String,
        var ownPqEkB64: String,
        val pastPqKeys: MutableList<PqEpochSecret> = mutableListOf(),
        var peerPqEpochId: Long? = null,
        var peerPqEkB64: String? = null,
        var lastEncapsulatedPqEpoch: Long? = null,
        var msgsSinceLastSpqr: Long = 0,
        var activeSpqrCt: CachedSpqrCt? = null,
        val skippedKeys: MutableList<SkippedKeyEntry> = mutableListOf(),
        var hasReceived: Boolean = false,
    ) {
        fun deepCopy(): RatchetCoreState = copy(
            pastPqKeys = pastPqKeys.toMutableList(),
            skippedKeys = skippedKeys.toMutableList(),
        )
    }

    data class SessionState(
        val version: Int = 1,
        var primary: RatchetCoreState,
        val secondary: MutableList<RatchetCoreState> = mutableListOf(),
    ) {
        fun deepCopy(): SessionState = SessionState(
            version = version,
            primary = primary.deepCopy(),
            secondary = secondary.map { it.deepCopy() }.toMutableList(),
        )
    }

    data class PqxdhHeader(
        val senderIkEd: ByteArray,
        val senderIkX: ByteArray,
        val senderIkBindSig: ByteArray,
        val ekAPk: ByteArray,
        val spkId: Long,
        val opkId: Long?,
        val pqKeyId: Long,
        val isPqopk: Boolean,
        val pqCt: ByteArray,
    )

    private data class ParsedEnvelope(
        val pqxdh: PqxdhHeader?,
        val dhPub: ByteArray,
        val pn: Long,
        val n: Long,
        val spqr: Pair<Long, ByteArray>?,
        val nextPq: Pair<Long, ByteArray>?,
        val ciphertext: ByteArray,
    )

    data class TargetInput(val jid: String, val deviceId: Long)
    data class EncryptedEnvelopeOut(val jid: String, val deviceId: Long, val kex: String, val envelopeB64: String)
    data class EncryptOutput(
        val payloadB64: String?,
        val envelopes: List<EncryptedEnvelopeOut>,
        val updatedSessions: Map<String, SessionState>,
    )
    data class DecryptOutput(
        val plaintextBytes: ByteArray?,
        val session: SessionState,
        val pqxdhUsed: Boolean,
        val spqrRatchetUsed: Boolean,
        val consumedOpkId: Long?,
        val consumedPqopkId: Long?,
        val senderFingerprint: String,
    )

    private fun u32be(v: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()

    private fun u16be(v: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()).array()

    private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun computeFingerprint(ikEdPk: ByteArray, ikXPk: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("ward:pq:0:fp".toByteArray(Charsets.UTF_8))
        md.update(ikEdPk)
        md.update(ikXPk)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ikBindMsg(deviceId: Long, jid: String, ikXPk: ByteArray): ByteArray {
        val jb = jid.toByteArray(Charsets.UTF_8)
        require(jb.isNotEmpty() && jb.size <= 65535) { "invalid jid length" }
        return ByteArrayOutputStream().apply {
            write("ward:pq:0:ik-bind".toByteArray(Charsets.UTF_8))
            write(u32be(deviceId))
            write(u16be(jb.size))
            write(jb)
            write(ikXPk)
        }.toByteArray()
    }

    private fun prekeySigMsg(tag: String, id: Long, keyBytes: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(tag.toByteArray(Charsets.UTF_8))
            write(u32be(id))
            write(keyBytes)
        }.toByteArray()

    private fun edSign(skBytes: ByteArray, msg: ByteArray): ByteArray {
        val priv = Ed25519PrivateKeyParameters(skBytes, 0)
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(msg, 0, msg.size)
        return signer.generateSignature()
    }

    private fun edVerify(pkBytes: ByteArray, msg: ByteArray, sigBytes: ByteArray, label: String) {
        val pub = Ed25519PublicKeyParameters(pkBytes, 0)
        val verifier = Ed25519Signer()
        verifier.init(false, pub)
        verifier.update(msg, 0, msg.size)
        require(verifier.verifySignature(sigBytes)) { "$label signature verification failed" }
    }

    private fun generateX25519Pair(): Pair<ByteArray, ByteArray> {
        val sk = X25519PrivateKeyParameters(rng)
        return sk.encoded to sk.generatePublicKey().encoded
    }

    private fun x25519Dh(skBytes: ByteArray, pkBytes: ByteArray): ByteArray {
        val priv = X25519PrivateKeyParameters(skBytes, 0)
        val pub = X25519PublicKeyParameters(pkBytes, 0)
        val agree = X25519Agreement()
        agree.init(priv)
        val out = ByteArray(agree.agreementSize)
        agree.calculateAgreement(pub, out, 0)
        require(!out.all { it == 0.toByte() }) { "non-contributory X25519 DH output" }
        return out
    }

    private fun generateMlkemPair(): Pair<ByteArray, ByteArray> {
        val kpg = MLKEMKeyPairGenerator()
        kpg.init(MLKEMKeyGenerationParameters(rng, MLKEMParameters.ml_kem_1024))
        val kp = kpg.generateKeyPair()
        val priv = kp.private as MLKEMPrivateKeyParameters
        val pub = kp.public as MLKEMPublicKeyParameters
        val seed = priv.seed
        val ek = pub.encoded
        require(seed.size == MLKEM1024_SEED_LEN) { "unexpected ml-kem seed length ${seed.size}" }
        require(ek.size == MLKEM1024_EK_LEN) { "unexpected ml-kem ek length ${ek.size}" }
        return seed to ek
    }

    private fun mlkemEncapsulate(ekBytes: ByteArray): Pair<ByteArray, ByteArray> {
        require(ekBytes.size == MLKEM1024_EK_LEN) { "ml-kem-1024 ek must be $MLKEM1024_EK_LEN bytes, got ${ekBytes.size}" }
        val ek = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, ekBytes)
        val gen = MLKEMGenerator(rng)
        val res = gen.generateEncapsulated(ek)
        return res.encapsulation to res.secret
    }

    private fun mlkemDecapsulate(seedBytes: ByteArray, ctBytes: ByteArray): ByteArray {
        require(seedBytes.size == MLKEM1024_SEED_LEN) { "ml-kem-1024 seed must be $MLKEM1024_SEED_LEN bytes" }
        require(ctBytes.size == MLKEM1024_CT_LEN) { "ml-kem-1024 ct must be $MLKEM1024_CT_LEN bytes" }
        val dk = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, seedBytes)
        return MLKEMExtractor(dk).extractSecret(ctBytes)
    }

    private fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA512Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        val out = ByteArray(mac.macSize)
        mac.doFinal(out, 0)
        return out
    }

    private fun hkdfSha512(salt: ByteArray, ikm: ByteArray, info: ByteArray, len: Int): ByteArray {
        val gen = HKDFBytesGenerator(SHA512Digest())
        gen.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(len)
        gen.generateBytes(out, 0, len)
        return out
    }

    private fun hkdfSha512Expand(prk: ByteArray, info: ByteArray, len: Int): ByteArray {
        val gen = HKDFBytesGenerator(SHA512Digest())
        gen.init(HKDFParameters.skipExtractParameters(prk, info))
        val out = ByteArray(len)
        gen.generateBytes(out, 0, len)
        return out
    }

    private fun aeadEncrypt(key: ByteArray, nonce: ByteArray, pt: ByteArray, ad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(ad)
        return cipher.doFinal(pt)
    }

    private fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ct: ByteArray, ad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(ad)
        return cipher.doFinal(ct)
    }

    private fun makeSpk(ikEdSk: ByteArray, id: Long): SpkRecord {
        val (sk, pk) = generateX25519Pair()
        val sig = edSign(ikEdSk, prekeySigMsg("ward:pq:0:spk", id, pk))
        return SpkRecord(id, b64Encode(sk), b64Encode(pk), b64Encode(sig))
    }

    private fun makePqPrekey(ikEdSk: ByteArray, tag: String, id: Long): PqPrekeyRecord {
        val (seed, ek) = generateMlkemPair()
        val sig = edSign(ikEdSk, prekeySigMsg(tag, id, ek))
        return PqPrekeyRecord(id, b64Encode(seed), b64Encode(ek), b64Encode(sig))
    }

    private fun makeOpk(id: Long): OpkRecord {
        val (sk, pk) = generateX25519Pair()
        return OpkRecord(id, b64Encode(sk), b64Encode(pk))
    }

    fun initIdentity(deviceId: Long, ownJid: String, numOpks: Int = 100, numPqopks: Int = 100): Pair<IdentityState, PublicBundle> {
        require(ownJid.isNotEmpty() && ownJid.toByteArray(Charsets.UTF_8).size <= 65535)
        val edPriv = Ed25519PrivateKeyParameters(rng)
        val ikEdSk = edPriv.encoded
        val ikEdPk = edPriv.generatePublicKey().encoded
        val (ikXSk, ikXPk) = generateX25519Pair()
        val ikBindSig = edSign(ikEdSk, ikBindMsg(deviceId, ownJid, ikXPk))
        val fp = computeFingerprint(ikEdPk, ikXPk)
        val spk = makeSpk(ikEdSk, 1)
        val pqspk = makePqPrekey(ikEdSk, "ward:pq:0:pqspk", 1)
        val opks = (1..numOpks).map { makeOpk(it.toLong()) }.toMutableList()
        val pqopks = (1..numPqopks).map { makePqPrekey(ikEdSk, "ward:pq:0:pqopk", it.toLong()) }.toMutableList()
        val state = IdentityState(
            version = 1,
            deviceId = deviceId,
            ownJid = ownJid,
            ikEdSkB64 = b64Encode(ikEdSk),
            ikEdPkB64 = b64Encode(ikEdPk),
            ikXSkB64 = b64Encode(ikXSk),
            ikXPkB64 = b64Encode(ikXPk),
            ikBindSigB64 = b64Encode(ikBindSig),
            fingerprint = fp,
            spk = spk,
            pqspk = pqspk,
            opks = opks,
            pqopks = pqopks,
            nextSpkId = 2,
            nextPqspkId = 2,
            nextOpkId = numOpks + 1L,
            nextPqopkId = numPqopks + 1L,
        )
        return state to exportBundle(state, ownJid)
    }

    fun exportBundle(state: IdentityState, ownJid: String): PublicBundle {
        require(state.ownJid == ownJid) { "own_jid mismatch" }
        return PublicBundle(
            deviceId = state.deviceId,
            ikEdB64 = state.ikEdPkB64,
            ikXB64 = state.ikXPkB64,
            ikBindSigB64 = state.ikBindSigB64,
            fingerprint = state.fingerprint,
            spkId = state.spk.id,
            spkB64 = state.spk.pkB64,
            spksB64 = state.spk.sigB64,
            pqspkId = state.pqspk.id,
            pqspkB64 = state.pqspk.ekB64,
            pqspksB64 = state.pqspk.sigB64,
            opks = state.opks.map { PublicOpk(it.id, it.pkB64) },
            pqopks = state.pqopks.map { PublicPqopk(it.id, it.ekB64, it.sigB64) },
        )
    }

    fun rotatePrekeys(
        state: IdentityState,
        ownJid: String,
        minOpks: Int,
        targetOpks: Int,
        minPqopks: Int,
        targetPqopks: Int,
        rotateSpk: Boolean,
        rotatePqspk: Boolean,
    ): Pair<PublicBundle, Boolean> {
        require(state.ownJid == ownJid)
        val ikEdSk = b64DecodeExact(state.ikEdSkB64, 32, "ik_ed_sk")
        var changed = false
        if (rotateSpk) {
            val id = state.nextSpkId++
            state.prevSpks.add(state.spk)
            while (state.prevSpks.size > MAX_PREV_PREKEYS) state.prevSpks.removeAt(0)
            state.spk = makeSpk(ikEdSk, id)
            changed = true
        }
        if (rotatePqspk) {
            val id = state.nextPqspkId++
            state.prevPqspks.add(state.pqspk)
            while (state.prevPqspks.size > MAX_PREV_PREKEYS) state.prevPqspks.removeAt(0)
            state.pqspk = makePqPrekey(ikEdSk, "ward:pq:0:pqspk", id)
            changed = true
        }
        if (state.opks.size < minOpks) {
            while (state.opks.size < targetOpks) state.opks.add(makeOpk(state.nextOpkId++))
            changed = true
        }
        if (state.pqopks.size < minPqopks) {
            while (state.pqopks.size < targetPqopks) state.pqopks.add(makePqPrekey(ikEdSk, "ward:pq:0:pqopk", state.nextPqopkId++))
            changed = true
        }
        return exportBundle(state, ownJid) to changed
    }

    private data class VerifiedBundle(
        val ikEd: ByteArray,
        val ikX: ByteArray,
        val fingerprint: String,
        val spkId: Long,
        val spk: ByteArray,
        val pqspkId: Long,
        val pqspk: ByteArray,
        val opks: List<Pair<Long, ByteArray>>,
        val pqopks: List<Pair<Long, ByteArray>>,
    )

    private fun parseAndVerifyBundle(ownJid: String, peerJid: String, peerDev: Long, b: PublicBundle): VerifiedBundle {
        require(ownJid.isNotEmpty() && peerJid.isNotEmpty())
        require(b.deviceId == peerDev) { "bundle device_id ${b.deviceId} != $peerDev" }
        val ikEd = b64DecodeExact(b.ikEdB64, 32, "ik_ed")
        val ikX = b64DecodeExact(b.ikXB64, 32, "ik_x")
        val ikBindSig = b64DecodeExact(b.ikBindSigB64, 64, "ik_bind_sig")
        edVerify(ikEd, ikBindMsg(peerDev, peerJid, ikX), ikBindSig, "ik_bind")
        val fp = computeFingerprint(ikEd, ikX)
        if (b.fingerprint.isNotEmpty()) require(b.fingerprint.equals(fp, ignoreCase = true)) { "fingerprint mismatch" }
        val spk = b64DecodeExact(b.spkB64, 32, "spk")
        val spks = b64DecodeExact(b.spksB64, 64, "spks")
        edVerify(ikEd, prekeySigMsg("ward:pq:0:spk", b.spkId, spk), spks, "spk")
        val pqspk = b64DecodeExact(b.pqspkB64, MLKEM1024_EK_LEN, "pqspk")
        val pqspks = b64DecodeExact(b.pqspksB64, 64, "pqspks")
        edVerify(ikEd, prekeySigMsg("ward:pq:0:pqspk", b.pqspkId, pqspk), pqspks, "pqspk")
        val opks = b.opks.map { it.id to b64DecodeExact(it.pkB64, 32, "opk") }
        val pqopks = b.pqopks.map {
            val ek = b64DecodeExact(it.ekB64, MLKEM1024_EK_LEN, "pqopk.ek")
            val sig = b64DecodeExact(it.sigB64, 64, "pqopk.sig")
            edVerify(ikEd, prekeySigMsg("ward:pq:0:pqopk", it.id, ek), sig, "pqopk")
            it.id to ek
        }
        return VerifiedBundle(ikEd, ikX, fp, b.spkId, spk, b.pqspkId, pqspk, opks, pqopks)
    }

    fun verifyBundle(ownJid: String, peerJid: String, peerDev: Long, b: PublicBundle): String =
        parseAndVerifyBundle(ownJid, peerJid, peerDev, b).fingerprint

    private fun pqxdhInfo(initJid: String, initDev: Long, respJid: String, respDev: Long): ByteArray {
        val ib = initJid.toByteArray(Charsets.UTF_8)
        val rb = respJid.toByteArray(Charsets.UTF_8)
        return ByteArrayOutputStream().apply {
            write("ward:pq:0:pqxdh".toByteArray(Charsets.UTF_8))
            write(u16be(ib.size)); write(ib); write(u32be(initDev))
            write(u16be(rb.size)); write(rb); write(u32be(respDev))
        }.toByteArray()
    }

    private fun derivePqxdhKeys(
        dh1: ByteArray, dh2: ByteArray, dh3: ByteArray, dh4: ByteArray?, ssPq: ByteArray,
        initJid: String, initDev: Long, respJid: String, respDev: Long,
    ): Pair<ByteArray, ByteArray> {
        val ikm = ByteArrayOutputStream().apply {
            write(ByteArray(32) { 0xFF.toByte() })
            write(dh1); write(dh2); write(dh3)
            if (dh4 != null) write(dh4)
            write(ssPq)
        }.toByteArray()
        val okm = hkdfSha512(ByteArray(64), ikm, pqxdhInfo(initJid, initDev, respJid, respDev), 64)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64)
    }

    fun initSession(
        identity: IdentityState,
        ownJid: String,
        peerJid: String,
        peerDeviceId: Long,
        bundle: PublicBundle,
    ): Pair<SessionState, String> {
        require(identity.ownJid == ownJid)
        val v = parseAndVerifyBundle(ownJid, peerJid, peerDeviceId, bundle)
        val (ekASk, ekAPk) = generateX25519Pair()
        val (pqKeyId, isPqopk, pqEkBytes) = if (v.pqopks.isNotEmpty()) {
            val picked = v.pqopks[rng.nextInt(v.pqopks.size)]
            Triple(picked.first, true, picked.second)
        } else {
            Triple(v.pqspkId, false, v.pqspk)
        }
        val (pqCt, ssPq) = mlkemEncapsulate(pqEkBytes)
        val opk = if (v.opks.isNotEmpty()) v.opks[rng.nextInt(v.opks.size)] else null
        val ikXSk = b64DecodeExact(identity.ikXSkB64, 32, "ik_x_sk")
        val dh1 = x25519Dh(ikXSk, v.spk)
        val dh2 = x25519Dh(ekASk, v.ikX)
        val dh3 = x25519Dh(ekASk, v.spk)
        val dh4 = opk?.let { x25519Dh(ekASk, it.second) }
        val (rk0, ckInit) = derivePqxdhKeys(dh1, dh2, dh3, dh4, ssPq, ownJid, identity.deviceId, peerJid, peerDeviceId)
        val (dhsSk, dhsPk) = generateX25519Pair()
        val (ownPqSeed, ownPqEk) = generateMlkemPair()
        val core = RatchetCoreState(
            peerJid = peerJid,
            peerDeviceId = peerDeviceId,
            peerIkEdB64 = b64Encode(v.ikEd),
            peerIkXB64 = b64Encode(v.ikX),
            peerFingerprint = v.fingerprint,
            rkB64 = b64Encode(rk0),
            ckSB64 = b64Encode(ckInit),
            ckRB64 = null,
            dhsSkB64 = b64Encode(dhsSk),
            dhsPkB64 = b64Encode(dhsPk),
            dhrB64 = b64Encode(v.spk),
            pendingPqxdh = PendingPqxdh(
                ekAPkB64 = b64Encode(ekAPk),
                spkId = v.spkId,
                opkId = opk?.first,
                pqKeyId = pqKeyId,
                isPqopk = isPqopk,
                pqCtB64 = b64Encode(pqCt),
            ),
            ownPqEpochId = 1,
            ownPqSeedB64 = b64Encode(ownPqSeed),
            ownPqEkB64 = b64Encode(ownPqEk),
        )
        return SessionState(1, core) to v.fingerprint
    }

    private data class ResponderInitResult(val core: RatchetCoreState, val consumedOpkId: Long?, val consumedPqopkId: Long?)

    private fun respondPqxdh(
        identity: IdentityState,
        ownJid: String,
        senderJid: String,
        senderDev: Long,
        hdr: PqxdhHeader,
        senderDhPub: ByteArray,
    ): ResponderInitResult {
        require(identity.ownJid == ownJid)
        edVerify(hdr.senderIkEd, ikBindMsg(senderDev, senderJid, hdr.senderIkX), hdr.senderIkBindSig, "ik_bind")
        require(hdr.pqCt.size == MLKEM1024_CT_LEN) { "invalid pqxdh ct length" }
        val spk = if (identity.spk.id == hdr.spkId) identity.spk
        else identity.prevSpks.find { it.id == hdr.spkId }
            ?: error("unknown spk_id ${hdr.spkId}")
        val (pqSeedB64, consumedPqopkId) = if (hdr.isPqopk) {
            val rec = identity.pqopks.find { it.id == hdr.pqKeyId }
                ?: error("unknown or consumed pqopk_id ${hdr.pqKeyId}")
            rec.seedB64 to rec.id
        } else {
            val rec = if (identity.pqspk.id == hdr.pqKeyId) identity.pqspk
            else identity.prevPqspks.find { it.id == hdr.pqKeyId }
                ?: error("unknown pqspk_id ${hdr.pqKeyId}")
            rec.seedB64 to null
        }
        val (opkSkB64, consumedOpkId) = if (hdr.opkId != null) {
            val rec = identity.opks.find { it.id == hdr.opkId }
                ?: error("unknown or consumed opk_id ${hdr.opkId}")
            rec.skB64 to rec.id
        } else null to null

        val ssPq = mlkemDecapsulate(b64DecodeExact(pqSeedB64, MLKEM1024_SEED_LEN, "pq_seed"), hdr.pqCt)
        val spkSk = b64DecodeExact(spk.skB64, 32, "spk_sk")
        val ikXSk = b64DecodeExact(identity.ikXSkB64, 32, "ik_x_sk")
        val dh1 = x25519Dh(spkSk, hdr.senderIkX)
        val dh2 = x25519Dh(ikXSk, hdr.ekAPk)
        val dh3 = x25519Dh(spkSk, hdr.ekAPk)
        val dh4 = opkSkB64?.let { x25519Dh(b64DecodeExact(it, 32, "opk_sk"), hdr.ekAPk) }
        val (rk0, ckInit) = derivePqxdhKeys(dh1, dh2, dh3, dh4, ssPq, senderJid, senderDev, ownJid, identity.deviceId)
        val (ownPqSeed, ownPqEk) = generateMlkemPair()
        val fp = computeFingerprint(hdr.senderIkEd, hdr.senderIkX)
        val core = RatchetCoreState(
            peerJid = senderJid,
            peerDeviceId = senderDev,
            peerIkEdB64 = b64Encode(hdr.senderIkEd),
            peerIkXB64 = b64Encode(hdr.senderIkX),
            peerFingerprint = fp,
            rkB64 = b64Encode(rk0),
            ckSB64 = null,
            ckRB64 = b64Encode(ckInit),
            dhsSkB64 = spk.skB64,
            dhsPkB64 = spk.pkB64,
            dhrB64 = b64Encode(senderDhPub),
            needsSendRatchet = true,
            initialPqxdhEkB64 = b64Encode(hdr.ekAPk),
            ownPqEpochId = 1,
            ownPqSeedB64 = b64Encode(ownPqSeed),
            ownPqEkB64 = b64Encode(ownPqEk),
        )
        return ResponderInitResult(core, consumedOpkId, consumedPqopkId)
    }

    private fun kdfChainStep(ck: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
        val seed = hmacSha512(ck, byteArrayOf(0x01))
        val ckNext = hmacSha512(ck, byteArrayOf(0x02)).copyOfRange(0, 32)
        val okm = hkdfSha512Expand(seed, "ward:pq:0:msg-aead".toByteArray(Charsets.UTF_8), 44)
        return Triple(okm.copyOfRange(0, 32), okm.copyOfRange(32, 44), ckNext)
    }

    private fun kdfRkDh(rk: ByteArray, dhOut: ByteArray): Pair<ByteArray, ByteArray> {
        val okm = hkdfSha512(rk, dhOut, "ward:pq:0:dr-dh".toByteArray(Charsets.UTF_8), 64)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64)
    }

    private fun kdfRkDhSpqr(rk: ByteArray, dhOut: ByteArray, ssPq: ByteArray, eid: Long): Pair<ByteArray, ByteArray> {
        val ikm = ByteArrayOutputStream(64).apply { write(dhOut); write(ssPq) }.toByteArray()
        val info = ByteArrayOutputStream(20).apply {
            write("ward:pq:0:dr-pq".toByteArray(Charsets.UTF_8))
            write(u32be(eid))
        }.toByteArray()
        val okm = hkdfSha512(rk, ikm, info, 64)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64)
    }

    private fun outerAd(senderJid: String, senderDev: Long): ByteArray {
        val jb = senderJid.toByteArray(Charsets.UTF_8)
        return ByteArrayOutputStream().apply {
            write("ward:pq:0:sce".toByteArray(Charsets.UTF_8))
            write(u16be(jb.size)); write(jb); write(u32be(senderDev))
        }.toByteArray()
    }

    private fun envelopeAd(
        ikEdSender: ByteArray, ikXSender: ByteArray,
        ikEdRecv: ByteArray, ikXRecv: ByteArray,
        senderDev: Long, recvDev: Long,
        dhPub: ByteArray, pn: Long, n: Long,
        spqr: Pair<Long, ByteArray>?,
        nextPq: Pair<Long, ByteArray>?,
        pqxdh: PqxdhHeader?,
    ): ByteArray = ByteArrayOutputStream().apply {
        write("ward:pq:0:msg".toByteArray(Charsets.UTF_8))
        write(ikEdSender); write(ikXSender); write(ikEdRecv); write(ikXRecv)
        write(u32be(senderDev)); write(u32be(recvDev))
        write(dhPub); write(u32be(pn)); write(u32be(n))
        if (spqr != null) {
            write(1); write(u32be(spqr.first)); write(sha256(spqr.second))
        } else {
            write(0); write(u32be(0)); write(sha256(ByteArray(0)))
        }
        if (nextPq != null) {
            write(1); write(u32be(nextPq.first)); write(nextPq.second)
        } else {
            write(0); write(u32be(0))
        }
        if (pqxdh != null) {
            write(1)
            write(pqxdh.ekAPk)
            write(u32be(pqxdh.spkId))
            if (pqxdh.opkId != null) { write(1); write(u32be(pqxdh.opkId)) }
            else { write(0); write(u32be(0)) }
            write(if (pqxdh.isPqopk) 1 else 0)
            write(u32be(pqxdh.pqKeyId))
            write(sha256(pqxdh.pqCt))
        } else {
            write(0)
        }
    }.toByteArray()

    private fun encodeEnvelope(
        pqxdh: PqxdhHeader?, dhPub: ByteArray, pn: Long, n: Long,
        spqr: Pair<Long, ByteArray>?, nextPq: Pair<Long, ByteArray>?, aeadCt: ByteArray,
    ): ByteArray {
        var flags = 0
        if (pqxdh != null) {
            flags = flags or FLAG_PQXDH
            if (pqxdh.opkId != null) flags = flags or FLAG_HAS_OPK
            if (pqxdh.isPqopk) flags = flags or FLAG_IS_PQOPK
        }
        if (spqr != null) flags = flags or FLAG_HAS_SPQR_CT
        if (nextPq != null) flags = flags or FLAG_HAS_NEXT_PQ_EK

        return ByteArrayOutputStream().apply {
            write(ENV_VERSION.toInt())
            write(flags)
            if (pqxdh != null) {
                write(pqxdh.senderIkEd); write(pqxdh.senderIkX); write(pqxdh.senderIkBindSig)
                write(pqxdh.ekAPk); write(u32be(pqxdh.spkId))
                pqxdh.opkId?.let { write(u32be(it)) }
                write(u32be(pqxdh.pqKeyId)); write(pqxdh.pqCt)
            }
            write(dhPub); write(u32be(pn)); write(u32be(n))
            spqr?.let { write(u32be(it.first)); write(it.second) }
            nextPq?.let { write(u32be(it.first)); write(it.second) }
            write(aeadCt)
        }.toByteArray()
    }

    private fun decodeEnvelope(raw: ByteArray, expectedKex: String): ParsedEnvelope {
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        fun readBytes(len: Int, label: String): ByteArray {
            require(buf.remaining() >= len) { "truncated envelope reading $label" }
            return ByteArray(len).also { buf.get(it) }
        }
        fun readU32(label: String): Long {
            require(buf.remaining() >= 4) { "truncated envelope reading $label" }
            return buf.int.toLong() and 0xFFFF_FFFFL
        }
        val ver = readBytes(1, "version")[0]
        require(ver == ENV_VERSION) { "unsupported envelope version $ver" }
        val flags = readBytes(1, "flags")[0].toInt() and 0xFF
        require((flags and VALID_FLAGS_MASK.inv()) == 0) { "unknown envelope flags set" }
        val isPqxdh = (flags and FLAG_PQXDH) != 0
        require((expectedKex == "pqxdh" && isPqxdh) || (expectedKex == "dr" && !isPqxdh)) {
            "kex mismatch: $expectedKex vs isPqxdh=$isPqxdh"
        }
        val pqxdh = if (isPqxdh) {
            val sIkEd = readBytes(32, "sender_ik_ed")
            val sIkX = readBytes(32, "sender_ik_x")
            val sBind = readBytes(64, "sender_ik_bind_sig")
            val ekA = readBytes(32, "ek_a_pk")
            val spkId = readU32("spk_id")
            val opkId = if ((flags and FLAG_HAS_OPK) != 0) readU32("opk_id") else null
            val isPqopk = (flags and FLAG_IS_PQOPK) != 0
            val pqKeyId = readU32("pq_key_id")
            val pqCt = readBytes(MLKEM1024_CT_LEN, "pqxdh_ct")
            PqxdhHeader(sIkEd, sIkX, sBind, ekA, spkId, opkId, pqKeyId, isPqopk, pqCt)
        } else {
            require((flags and (FLAG_HAS_OPK or FLAG_IS_PQOPK)) == 0) { "invalid pqxdh flags on dr" }
            null
        }
        val dhPub = readBytes(32, "dh_pub")
        val pn = readU32("pn")
        val n = readU32("n")
        val spqr = if ((flags and FLAG_HAS_SPQR_CT) != 0) {
            readU32("pq_target_id") to readBytes(MLKEM1024_CT_LEN, "spqr_ct")
        } else null
        val nextPq = if ((flags and FLAG_HAS_NEXT_PQ_EK) != 0) {
            readU32("next_pq_epoch_id") to readBytes(MLKEM1024_EK_LEN, "next_pq_ek")
        } else null
        val rem = buf.remaining()
        require(rem == 48 || rem == 60) { "unexpected inner ciphertext length: $rem" }
        val ct = ByteArray(rem).also { buf.get(it) }
        return ParsedEnvelope(pqxdh, dhPub, pn, n, spqr, nextPq, ct)
    }

    private fun skipMessageKeys(core: RatchetCoreState, until: Long) {
        require(until >= core.nr) { "cannot skip backwards" }
        val count = until - core.nr
        require(count <= MAX_SKIP) { "skipped message count $count exceeds MAX_SKIP" }
        if (count == 0L) return
        val dhPubB64 = core.dhrB64 ?: error("missing dhr while skipping")
        while (core.nr < until) {
            val ck = b64DecodeExact(core.ckRB64 ?: error("missing ck_r"), 32, "ck_r")
            val (mk, nonce, ckNext) = kdfChainStep(ck)
            val n = core.nr++
            core.ckRB64 = b64Encode(ckNext)
            core.skippedKeys.add(SkippedKeyEntry(dhPubB64, n, b64Encode(mk), b64Encode(nonce)))
            while (core.skippedKeys.size > MAX_SKIPPED_CACHE) core.skippedKeys.removeAt(0)
        }
    }

    private fun maybeRotateOwnPqOnSend(core: RatchetCoreState) {
        if (core.msgsSinceLastSpqr > 0 && core.msgsSinceLastSpqr % SPQR_INTERVAL == 0L && core.pastPqKeys.size < MAX_PAST_PQ_KEYS) {
            val oldEpoch = core.ownPqEpochId
            val oldSeed = core.ownPqSeedB64
            val (newSeed, newEk) = generateMlkemPair()
            core.ownPqEpochId++
            core.ownPqSeedB64 = b64Encode(newSeed)
            core.ownPqEkB64 = b64Encode(newEk)
            core.pastPqKeys.add(PqEpochSecret(oldEpoch, oldSeed))
        }
    }

    private fun encryptCore(identity: IdentityState, core: RatchetCoreState, innerPlaintext: ByteArray): Pair<String, String> {
        val peerEid = core.peerPqEpochId
        val peerEkB64 = core.peerPqEkB64
        val hasFreshPeerPq = peerEid != null && peerEkB64 != null && core.lastEncapsulatedPqEpoch != peerEid
        val triggerRatchet = core.needsSendRatchet || core.ckSB64 == null ||
            (core.msgsSinceLastSpqr >= SPQR_INTERVAL && hasFreshPeerPq && core.dhrB64 != null)

        if (triggerRatchet) {
            val dhr = b64DecodeExact(core.dhrB64 ?: error("missing dhr"), 32, "dhr")
            val (newDhsSk, newDhsPk) = generateX25519Pair()
            val dhOut = x25519Dh(newDhsSk, dhr)
            val rk = b64DecodeExact(core.rkB64, 32, "rk")
            val (rkNext, ckSNext, activeSpqr) = if (hasFreshPeerPq) {
                val (ct, ss) = mlkemEncapsulate(b64DecodeExact(peerEkB64!!, MLKEM1024_EK_LEN, "peer_pq_ek"))
                val (rn, cn) = kdfRkDhSpqr(rk, dhOut, ss, peerEid!!)
                core.lastEncapsulatedPqEpoch = peerEid
                core.msgsSinceLastSpqr = 0
                Triple(rn, cn, CachedSpqrCt(peerEid, b64Encode(ct)))
            } else {
                val (rn, cn) = kdfRkDh(rk, dhOut)
                Triple(rn, cn, null)
            }
            core.pn = core.ns
            core.ns = 0
            core.dhsSkB64 = b64Encode(newDhsSk)
            core.dhsPkB64 = b64Encode(newDhsPk)
            core.rkB64 = b64Encode(rkNext)
            core.ckSB64 = b64Encode(ckSNext)
            core.needsSendRatchet = false
            core.activeSpqrCt = activeSpqr
        }

        maybeRotateOwnPqOnSend(core)
        val ckS = b64DecodeExact(core.ckSB64 ?: error("missing ck_s"), 32, "ck_s")
        val (mk, nonce, ckNext) = kdfChainStep(ckS)
        val n = core.ns++
        core.ckSB64 = b64Encode(ckNext)
        core.msgsSinceLastSpqr++

        val ikEdPk = b64DecodeExact(identity.ikEdPkB64, 32, "ik_ed_pk")
        val ikXPk = b64DecodeExact(identity.ikXPkB64, 32, "ik_x_pk")
        val ikBindSig = b64DecodeExact(identity.ikBindSigB64, 64, "ik_bind_sig")
        val pqxdhHdr = core.pendingPqxdh?.let {
            PqxdhHeader(
                ikEdPk, ikXPk, ikBindSig,
                b64DecodeExact(it.ekAPkB64, 32, "ek_a_pk"),
                it.spkId, it.opkId, it.pqKeyId, it.isPqopk,
                b64DecodeExact(it.pqCtB64, MLKEM1024_CT_LEN, "pq_ct"),
            )
        }
        val dhsPk = b64DecodeExact(core.dhsPkB64, 32, "dhs_pk")
        val spqrPair = core.activeSpqrCt?.let { it.pqTargetId to b64Decode(it.pqCtB64) }
        val nextPqPair = core.ownPqEpochId to b64DecodeExact(core.ownPqEkB64, MLKEM1024_EK_LEN, "own_pq_ek")
        val ad = envelopeAd(
            ikEdPk, ikXPk,
            b64DecodeExact(core.peerIkEdB64, 32, "peer_ik_ed"),
            b64DecodeExact(core.peerIkXB64, 32, "peer_ik_x"),
            identity.deviceId, core.peerDeviceId,
            dhsPk, core.pn, n, spqrPair, nextPqPair, pqxdhHdr,
        )
        val ct = aeadEncrypt(mk, nonce, innerPlaintext, ad)
        val rawEnv = encodeEnvelope(pqxdhHdr, dhsPk, core.pn, n, spqrPair, nextPqPair, ct)
        return (if (pqxdhHdr != null) "pqxdh" else "dr") to b64Encode(rawEnv)
    }

    private fun tryDecryptWithCore(
        identity: IdentityState,
        core: RatchetCoreState,
        env: ParsedEnvelope,
        senderJid: String,
        senderDev: Long,
    ): Triple<RatchetCoreState, ByteArray, Boolean> {
        val peerIkEd = b64DecodeExact(core.peerIkEdB64, 32, "peer_ik_ed")
        val peerIkX = b64DecodeExact(core.peerIkXB64, 32, "peer_ik_x")
        if (env.pqxdh != null) {
            require(env.pqxdh.senderIkEd.contentEquals(peerIkEd) && env.pqxdh.senderIkX.contentEquals(peerIkX)) {
                "pqxdh identity keys do not match session"
            }
        }
        if (env.nextPq != null) {
            require(env.nextPq.second.size == MLKEM1024_EK_LEN) { "invalid next_pq_ek" }
        }
        val ikEdPk = b64DecodeExact(identity.ikEdPkB64, 32, "ik_ed_pk")
        val ikXPk = b64DecodeExact(identity.ikXPkB64, 32, "ik_x_pk")
        val ad = envelopeAd(
            peerIkEd, peerIkX, ikEdPk, ikXPk,
            senderDev, identity.deviceId, env.dhPub, env.pn, env.n,
            env.spqr, env.nextPq, env.pqxdh,
        )

        val cand = core.deepCopy()
        var spqrUsed = false
        var consumedTarget: Pair<Long, Boolean>? = null
        val dhPubB64 = b64Encode(env.dhPub)
        val skippedIdx = cand.skippedKeys.indexOfFirst { it.dhPubB64 == dhPubB64 && it.n == env.n }
        val innerPt = if (skippedIdx >= 0) {
            val sk = cand.skippedKeys.removeAt(skippedIdx)
            aeadDecrypt(b64Decode(sk.mkB64), b64Decode(sk.nonceB64), env.ciphertext, ad)
        } else {
            if (cand.dhrB64 != dhPubB64) {
                if (cand.ckRB64 != null) skipMessageKeys(cand, env.pn)
                val dhOut = x25519Dh(b64DecodeExact(cand.dhsSkB64, 32, "dhs_sk"), env.dhPub)
                val rk = b64DecodeExact(cand.rkB64, 32, "rk")
                val (rkNext, ckRNext) = if (env.spqr != null) {
                    val (tid, ct) = env.spqr
                    val (ssPq, wasCurrent) = if (cand.ownPqEpochId == tid) {
                        mlkemDecapsulate(b64DecodeExact(cand.ownPqSeedB64, MLKEM1024_SEED_LEN, "own_pq_seed"), ct) to true
                    } else {
                        val past = cand.pastPqKeys.find { it.epochId == tid }
                            ?: error("unknown or already consumed pq_target_id $tid")
                        mlkemDecapsulate(b64DecodeExact(past.seedB64, MLKEM1024_SEED_LEN, "past_pq_seed"), ct) to false
                    }
                    spqrUsed = true
                    consumedTarget = tid to wasCurrent
                    kdfRkDhSpqr(rk, dhOut, ssPq, tid)
                } else {
                    kdfRkDh(rk, dhOut)
                }
                cand.rkB64 = b64Encode(rkNext)
                cand.ckRB64 = b64Encode(ckRNext)
                cand.dhrB64 = dhPubB64
                cand.nr = 0
                cand.needsSendRatchet = true
            }
            require(env.n >= cand.nr) { "duplicate or stale message number ${env.n} < ${cand.nr}" }
            skipMessageKeys(cand, env.n)
            val ckR = b64DecodeExact(cand.ckRB64 ?: error("missing ck_r"), 32, "ck_r")
            val (mk, nonce, ckNext) = kdfChainStep(ckR)
            cand.ckRB64 = b64Encode(ckNext)
            cand.nr++
            aeadDecrypt(mk, nonce, env.ciphertext, ad)
        }

        consumedTarget?.let { (tid, wasCurrent) ->
            if (wasCurrent) {
                val (newSeed, newEk) = generateMlkemPair()
                cand.ownPqEpochId++
                cand.ownPqSeedB64 = b64Encode(newSeed)
                cand.ownPqEkB64 = b64Encode(newEk)
            } else {
                cand.pastPqKeys.removeAll { it.epochId == tid }
            }
        }
        env.nextPq?.let { (eid, ek) ->
            if (cand.peerPqEpochId == null || eid > cand.peerPqEpochId!!) {
                cand.peerPqEpochId = eid
                cand.peerPqEkB64 = b64Encode(ek)
            }
        }
        cand.pendingPqxdh = null
        cand.hasReceived = true
        cand.peerJid = senderJid
        cand.peerDeviceId = senderDev
        return Triple(cand, innerPt, spqrUsed)
    }

    fun encryptMessages(
        identity: IdentityState,
        sessions: Map<String, SessionState>,
        ownJid: String,
        plaintext: ByteArray?,
        targets: List<TargetInput>,
    ): EncryptOutput {
        require(identity.ownJid == ownJid && targets.isNotEmpty())
        val (payloadB64, innerPt) = if (plaintext == null || plaintext.isEmpty()) {
            null to ByteArray(32)
        } else {
            val key = ByteArray(32).also { rng.nextBytes(it) }
            val nonce = ByteArray(12).also { rng.nextBytes(it) }
            val ct = aeadEncrypt(key, nonce, plaintext, outerAd(ownJid, identity.deviceId))
            val outer = ByteArrayOutputStream(12 + ct.size).apply { write(nonce); write(ct) }.toByteArray()
            val inner = ByteArrayOutputStream(44).apply { write(key); write(nonce) }.toByteArray()
            b64Encode(outer) to inner
        }
        val outEnv = mutableListOf<EncryptedEnvelopeOut>()
        val updated = mutableMapOf<String, SessionState>()
        for (t in targets) {
            val k = "${t.jid}:${t.deviceId}"
            val sess = (sessions[k] ?: error("missing session for $k")).deepCopy()
            val (kex, envB64) = encryptCore(identity, sess.primary, innerPt)
            outEnv.add(EncryptedEnvelopeOut(t.jid, t.deviceId, kex, envB64))
            updated[k] = sess
        }
        return EncryptOutput(payloadB64, outEnv, updated)
    }

    fun decryptMessage(
        identity: IdentityState,
        sessionOpt: SessionState?,
        ownJid: String,
        senderJid: String,
        senderDev: Long,
        kex: String,
        envelopeB64: String,
        payloadB64Opt: String?,
    ): DecryptOutput {
        require(identity.ownJid == ownJid)
        val env = decodeEnvelope(b64Decode(envelopeB64), kex)
        val sessCopy = sessionOpt?.deepCopy()
        var pqxdhUsed = false
        var spqrUsed = false
        var consumedOpk: Long? = null
        var consumedPqopk: Long? = null
        val sess: SessionState
        val innerPt: ByteArray

        if (env.pqxdh == null) {
            sess = sessCopy ?: error("cannot decrypt 'dr' without session")
            val primaryAttempt = runCatching { tryDecryptWithCore(identity, sess.primary, env, senderJid, senderDev) }
            if (primaryAttempt.isSuccess) {
                val (newCore, pt, spqr) = primaryAttempt.getOrThrow()
                sess.primary = newCore
                innerPt = pt
                spqrUsed = spqr
            } else {
                var matched: Triple<Int, RatchetCoreState, Pair<ByteArray, Boolean>>? = null
                for (i in sess.secondary.indices.reversed()) {
                    val att = runCatching { tryDecryptWithCore(identity, sess.secondary[i], env, senderJid, senderDev) }
                    if (att.isSuccess) {
                        val (c, pt, spqr) = att.getOrThrow()
                        matched = Triple(i, c, pt to spqr)
                        break
                    }
                }
                val m = matched ?: throw primaryAttempt.exceptionOrNull()!!
                sess.secondary[m.first] = m.second
                innerPt = m.third.first
                spqrUsed = m.third.second
            }
        } else {
            val hdr = env.pqxdh
            val ekB64 = b64Encode(hdr.ekAPk)
            if (sessCopy != null && sessCopy.primary.initialPqxdhEkB64 == ekB64) {
                val (c, pt, spqr) = tryDecryptWithCore(identity, sessCopy.primary, env, senderJid, senderDev)
                sessCopy.primary = c; sess = sessCopy; innerPt = pt; spqrUsed = spqr
            } else if (sessCopy != null && sessCopy.secondary.any { it.initialPqxdhEkB64 == ekB64 }) {
                val idx = sessCopy.secondary.indexOfFirst { it.initialPqxdhEkB64 == ekB64 }
                val (c, pt, spqr) = tryDecryptWithCore(identity, sessCopy.secondary[idx], env, senderJid, senderDev)
                sessCopy.secondary[idx] = c; sess = sessCopy; innerPt = pt; spqrUsed = spqr
            } else {
                val initRes = respondPqxdh(identity, ownJid, senderJid, senderDev, hdr, env.dhPub)
                val (newCore, pt, spqr) = tryDecryptWithCore(identity, initRes.core, env, senderJid, senderDev)
                pqxdhUsed = true; spqrUsed = spqr
                consumedOpk = initRes.consumedOpkId; consumedPqopk = initRes.consumedPqopkId
                innerPt = pt
                if (sessCopy == null) {
                    sess = SessionState(1, newCore)
                } else {
                    val simUnconfirmed = sessCopy.primary.pendingPqxdh != null && !sessCopy.primary.hasReceived
                    val winTie = ownJid < senderJid || (ownJid == senderJid && identity.deviceId < senderDev)
                    if (simUnconfirmed && winTie) {
                        sessCopy.secondary.add(newCore)
                    } else {
                        sessCopy.secondary.add(sessCopy.primary)
                        sessCopy.primary = newCore
                    }
                    while (sessCopy.secondary.size > MAX_SECONDARY_SESSIONS) sessCopy.secondary.removeAt(0)
                    sess = sessCopy
                }
            }
        }

        val plaintextBytes = if (payloadB64Opt.isNullOrBlank()) {
            require(innerPt.size == 32 && innerPt.all { it == 0.toByte() }) { "invalid empty payload marker" }
            null
        } else {
            require(innerPt.size == 44) { "invalid inner key+nonce length" }
            val key = innerPt.copyOfRange(0, 32)
            val nonce = innerPt.copyOfRange(32, 44)
            val outer = b64Decode(payloadB64Opt)
            require(outer.size >= 12 + 16) { "truncated outer payload" }
            val outNonce = outer.copyOfRange(0, 12)
            require(outNonce.contentEquals(nonce)) { "outer payload nonce mismatch" }
            val outCt = outer.copyOfRange(12, outer.size)
            aeadDecrypt(key, nonce, outCt, outerAd(senderJid, senderDev))
        }

        consumedOpk?.let { oid -> identity.opks.removeAll { it.id == oid } }
        consumedPqopk?.let { pid -> identity.pqopks.removeAll { it.id == pid } }
        return DecryptOutput(plaintextBytes, sess, pqxdhUsed, spqrUsed, consumedOpk, consumedPqopk, sess.primary.peerFingerprint)
    }
}
