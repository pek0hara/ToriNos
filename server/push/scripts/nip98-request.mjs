// Sends a NIP-98 signed request to the push server (manual checks and operations).
// usage: node scripts/nip98-request.mjs <METHOD> <URL> [json-body]
// The secret key comes from NOSTR_SECRET_HEX; without it a throwaway key is generated.
import { schnorr } from "@noble/curves/secp256k1.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";

const [method, url, body] = process.argv.slice(2);
if (!method || !url) {
  console.error("usage: node scripts/nip98-request.mjs <METHOD> <URL> [json-body]");
  process.exit(2);
}
const secretKey = process.env.NOSTR_SECRET_HEX ? hexToBytes(process.env.NOSTR_SECRET_HEX) : schnorr.utils.randomSecretKey();
const pubkey = bytesToHex(schnorr.getPublicKey(secretKey));
const tags = [["u", url], ["method", method]];
if (body) tags.push(["payload", bytesToHex(sha256(new TextEncoder().encode(body)))]);
const created_at = Math.floor(Date.now() / 1000);
const idBytes = sha256(new TextEncoder().encode(JSON.stringify([0, pubkey, created_at, 27235, tags, ""])));
const event = { id: bytesToHex(idBytes), pubkey, created_at, kind: 27235, tags, content: "", sig: bytesToHex(schnorr.sign(idBytes, secretKey)) };

const res = await fetch(url, {
  method,
  headers: { authorization: "Nostr " + Buffer.from(JSON.stringify(event)).toString("base64"), "content-type": "application/json" },
  body,
});
console.log(res.status, await res.text());
console.error(`pubkey ${pubkey}`);
