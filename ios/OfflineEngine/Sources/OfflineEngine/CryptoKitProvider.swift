import CryptoKit
import Foundation
import OfflineEngineCore
import Security

/// The core's `CryptoProvider` on Apple platforms, implemented with CryptoKit (ADR 0003).
/// CryptoKit is Swift-only, so the Kotlin core cannot call it directly; the SDK passes this in.
public final class CryptoKitProvider: NSObject, CryptoProvider {
    public override init() {}

    public func hmacSha256(key: KotlinByteArray, data: KotlinByteArray) -> KotlinByteArray {
        let mac = HMAC<SHA256>.authenticationCode(for: Bytes.data(data), using: SymmetricKey(data: Bytes.data(key)))
        return Bytes.kotlin(Data(mac))
    }

    public func chachaSeal(key: KotlinByteArray, nonce: KotlinByteArray, plaintext: KotlinByteArray, aad: KotlinByteArray) -> KotlinByteArray {
        // Inputs come from the core (32-byte keys, 12-byte nonces): failure here is a programming error.
        let box = try! ChaChaPoly.seal(
            Bytes.data(plaintext),
            using: SymmetricKey(data: Bytes.data(key)),
            nonce: try! ChaChaPoly.Nonce(data: Bytes.data(nonce)),
            authenticating: Bytes.data(aad)
        )
        return Bytes.kotlin(box.ciphertext + box.tag)
    }

    public func chachaOpen(key: KotlinByteArray, nonce: KotlinByteArray, sealed: KotlinByteArray, aad: KotlinByteArray) -> KotlinByteArray? {
        let s = Bytes.data(sealed)
        guard s.count >= 16,
              let n = try? ChaChaPoly.Nonce(data: Bytes.data(nonce)),
              let box = try? ChaChaPoly.SealedBox(nonce: n, ciphertext: s.prefix(s.count - 16), tag: s.suffix(16)),
              let plain = try? ChaChaPoly.open(box, using: SymmetricKey(data: Bytes.data(key)), authenticating: Bytes.data(aad))
        else { return nil }
        return Bytes.kotlin(plain)
    }

    public func randomBytes(size: Int32) -> KotlinByteArray {
        var buf = [UInt8](repeating: 0, count: Int(size))
        let status = SecRandomCopyBytes(kSecRandomDefault, buf.count, &buf)
        precondition(status == errSecSuccess, "SecRandomCopyBytes failed")
        return Bytes.kotlin(Data(buf))
    }
}

/// ByteArray ↔ Data via the core's AppleBytes (one memcpy, not a per-byte loop).
public enum Bytes {
    public static func data(_ b: KotlinByteArray) -> Data { AppleBytes.shared.toData(bytes: b) }
    public static func kotlin(_ d: Data) -> KotlinByteArray { AppleBytes.shared.fromData(data: d) }
}
