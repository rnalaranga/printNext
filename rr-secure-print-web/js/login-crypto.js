(function (global) {
  'use strict';

  var cachedKeyPromise = null;
  var cachedKeyInfo = null;

  function fetchPublicKey(callback) {
    if (cachedKeyInfo) {
      callback(null, cachedKeyInfo);
      return;
    }
    var xhr = new XMLHttpRequest();
    xhr.open('GET', '/api/auth/public-key', true);
    xhr.onreadystatechange = function () {
      if (xhr.readyState !== 4) return;
      if (xhr.status === 200) {
        try {
          cachedKeyInfo = JSON.parse(xhr.responseText);
          callback(null, cachedKeyInfo);
        } catch (e) {
          callback(e, null);
        }
      } else {
        callback(new Error('Failed to fetch public key: HTTP ' + xhr.status), null);
      }
    };
    xhr.onerror = function () {
      callback(new Error('Network error fetching public key'), null);
    };
    xhr.send();
  }

  function base64ToBytes(b64) {
    var bin = global.atob(b64);
    var out = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) {
      out[i] = bin.charCodeAt(i);
    }
    return out;
  }

  function bytesToBase64(bytes) {
    var bin = '';
    for (var i = 0; i < bytes.length; i++) {
      bin += String.fromCharCode(bytes[i]);
    }
    return global.btoa(bin);
  }

  function utf8Bytes(str) {
    var encoded = unescape(encodeURIComponent(str));
    var out = [];
    for (var i = 0; i < encoded.length; i++) {
      out.push(encoded.charCodeAt(i) & 0xff);
    }
    return out;
  }

  function randomBytes(len) {
    var out = new Array(len);
    if (global.crypto && global.crypto.getRandomValues) {
      var buf = new Uint8Array(len);
      global.crypto.getRandomValues(buf);
      for (var i = 0; i < len; i++) out[i] = buf[i];
      return out;
    }
    for (var j = 0; j < len; j++) {
      out[j] = Math.floor(Math.random() * 256) & 0xff;
    }
    return out;
  }

  // ---- Pure-JS SHA-256 (ES5, works on HTTP LAN & embedded browsers) ----
  var SHA256_K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ];

  function rotr(x, n) {
    return (x >>> n) | (x << (32 - n));
  }

  function sha256(msgBytes) {
    var msg = msgBytes.slice();
    var bitLen = msg.length * 8;
    msg.push(0x80);
    while ((msg.length % 64) !== 56) {
      msg.push(0);
    }
    var hi = Math.floor(bitLen / 0x100000000);
    var lo = bitLen >>> 0;
    msg.push((hi >>> 24) & 0xff, (hi >>> 16) & 0xff, (hi >>> 8) & 0xff, hi & 0xff);
    msg.push((lo >>> 24) & 0xff, (lo >>> 16) & 0xff, (lo >>> 8) & 0xff, lo & 0xff);

    var h = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19];
    var w = new Array(64);
    for (var i = 0; i < msg.length; i += 64) {
      for (var t = 0; t < 16; t++) {
        var idx = i + t * 4;
        w[t] = ((msg[idx] << 24) | (msg[idx + 1] << 16) | (msg[idx + 2] << 8) | msg[idx + 3]) >>> 0;
      }
      for (t = 16; t < 64; t++) {
        var s0 = rotr(w[t - 15], 7) ^ rotr(w[t - 15], 18) ^ (w[t - 15] >>> 3);
        var s1 = rotr(w[t - 2], 17) ^ rotr(w[t - 2], 19) ^ (w[t - 2] >>> 10);
        w[t] = (w[t - 16] + s0 + w[t - 7] + s1) >>> 0;
      }
      var a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
      for (t = 0; t < 64; t++) {
        var S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        var ch = (e & f) ^ ((~e) & g);
        var temp1 = (hh + S1 + ch + SHA256_K[t] + w[t]) >>> 0;
        var S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        var maj = (a & b) ^ (a & c) ^ (b & c);
        var temp2 = (S0 + maj) >>> 0;
        hh = g; g = f; f = e; e = (d + temp1) >>> 0;
        d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
      }
      h[0] = (h[0] + a) >>> 0; h[1] = (h[1] + b) >>> 0; h[2] = (h[2] + c) >>> 0; h[3] = (h[3] + d) >>> 0;
      h[4] = (h[4] + e) >>> 0; h[5] = (h[5] + f) >>> 0; h[6] = (h[6] + g) >>> 0; h[7] = (h[7] + hh) >>> 0;
    }

    var out = [];
    for (i = 0; i < 8; i++) {
      out.push((h[i] >>> 24) & 0xff, (h[i] >>> 16) & 0xff, (h[i] >>> 8) & 0xff, h[i] & 0xff);
    }
    return out;
  }

  function mgf1Sha256(seed, maskLen) {
    var out = [];
    var counter = 0;
    while (out.length < maskLen) {
      var input = seed.slice();
      input.push((counter >>> 24) & 0xff, (counter >>> 16) & 0xff, (counter >>> 8) & 0xff, counter & 0xff);
      var digest = sha256(input);
      for (var i = 0; i < digest.length && out.length < maskLen; i++) {
        out.push(digest[i]);
      }
      counter++;
    }
    return out;
  }

  function oaepPadSha256(msgBytes, k) {
    var hLen = 32;
    if (msgBytes.length > k - 2 * hLen - 2) {
      throw new Error('Login payload too large for RSA-2048 OAEP');
    }
    var lHash = sha256([]);
    var psLen = k - msgBytes.length - 2 * hLen - 2;
    var db = lHash.slice();
    for (var i = 0; i < psLen; i++) db.push(0x00);
    db.push(0x01);
    for (i = 0; i < msgBytes.length; i++) db.push(msgBytes[i]);

    var seed = randomBytes(hLen);
    var dbMask = mgf1Sha256(seed, k - hLen - 1);
    var maskedDb = new Array(db.length);
    for (i = 0; i < db.length; i++) maskedDb[i] = db[i] ^ dbMask[i];

    var seedMask = mgf1Sha256(maskedDb, hLen);
    var maskedSeed = new Array(hLen);
    for (i = 0; i < hLen; i++) maskedSeed[i] = seed[i] ^ seedMask[i];

    var em = [0x00];
    for (i = 0; i < maskedSeed.length; i++) em.push(maskedSeed[i]);
    for (i = 0; i < maskedDb.length; i++) em.push(maskedDb[i]);
    return em;
  }

  // ---- Pure-JS BigInt (base 2^15 limbs, little-endian) for RSA modPow ----
  var BASE_BITS = 15;
  var BASE = 1 << BASE_BITS;
  var BASE_MASK = BASE - 1;

  function trimLimbs(a) {
    var i = a.length - 1;
    while (i > 0 && a[i] === 0) i--;
    return a.slice(0, i + 1);
  }

  function bytesToLimbs(bytes) {
    var limbs = [0];
    for (var i = 0; i < bytes.length; i++) {
      var carry = bytes[i];
      for (var j = 0; j < limbs.length; j++) {
        var v = (limbs[j] << 8) + carry;
        limbs[j] = v & BASE_MASK;
        carry = v >>> BASE_BITS;
      }
      while (carry > 0) {
        limbs.push(carry & BASE_MASK);
        carry >>>= BASE_BITS;
      }
    }
    return trimLimbs(limbs);
  }

  function hexToBytes(hex) {
    var clean = (hex.length % 2 === 1) ? ('0' + hex) : hex;
    var out = [];
    for (var i = 0; i < clean.length; i += 2) {
      out.push(parseInt(clean.substr(i, 2), 16));
    }
    return out;
  }

  function limbsToFixedBytes(limbs, len) {
    var cur = limbs.slice();
    var out = new Array(len);
    for (var i = len - 1; i >= 0; i--) {
      var rem = 0;
      for (var j = cur.length - 1; j >= 0; j--) {
        var val = (rem << BASE_BITS) + cur[j];
        cur[j] = Math.floor(val / 256);
        rem = val % 256;
      }
      out[i] = rem;
    }
    return out;
  }

  function cmpLimbs(a, b) {
    if (a.length !== b.length) return a.length < b.length ? -1 : 1;
    for (var i = a.length - 1; i >= 0; i--) {
      if (a[i] !== b[i]) return a[i] < b[i] ? -1 : 1;
    }
    return 0;
  }

  function subLimbs(a, b) {
    var out = a.slice();
    var borrow = 0;
    for (var i = 0; i < out.length; i++) {
      var bi = i < b.length ? b[i] : 0;
      var diff = out[i] - bi - borrow;
      if (diff < 0) {
        diff += BASE;
        borrow = 1;
      } else {
        borrow = 0;
      }
      out[i] = diff;
    }
    return trimLimbs(out);
  }

  function mulLimbs(a, b) {
    var out = new Array(a.length + b.length);
    for (var k = 0; k < out.length; k++) out[k] = 0;
    for (var i = 0; i < a.length; i++) {
      var carry = 0;
      var ai = a[i];
      for (var j = 0; j < b.length; j++) {
        var prod = out[i + j] + ai * b[j] + carry;
        out[i + j] = prod & BASE_MASK;
        carry = Math.floor(prod / BASE);
      }
      if (carry > 0) out[i + b.length] += carry;
    }
    return trimLimbs(out);
  }

  function modLimbs(a, m) {
    if (cmpLimbs(a, m) < 0) return a;
    var rem = [0];
    for (var i = a.length - 1; i >= 0; i--) {
      for (var bit = BASE_BITS - 1; bit >= 0; bit--) {
        // rem = rem * 2 + bit
        var carry = (a[i] >>> bit) & 1;
        for (var j = 0; j < rem.length; j++) {
          var v = (rem[j] << 1) | carry;
          rem[j] = v & BASE_MASK;
          carry = v >>> BASE_BITS;
        }
        if (carry > 0) rem.push(carry);
        rem = trimLimbs(rem);
        if (cmpLimbs(rem, m) >= 0) {
          rem = subLimbs(rem, m);
        }
      }
    }
    return rem;
  }

  function modPowLimbs(base, expBytes, mod) {
    var result = [1];
    var cur = modLimbs(base, mod);
    for (var i = expBytes.length - 1; i >= 0; i--) {
      var b = expBytes[i];
      for (var bit = 0; bit < 8; bit++) {
        if ((b & (1 << bit)) !== 0) {
          result = modLimbs(mulLimbs(result, cur), mod);
        }
        cur = modLimbs(mulLimbs(cur, cur), mod);
      }
    }
    return result;
  }

  function encryptWithPureJs(keyInfo, jsonStr) {
    var modBytes = hexToBytes(keyInfo.n);
    var expBytes = hexToBytes(keyInfo.e);
    var k = modBytes.length;
    var em = oaepPadSha256(utf8Bytes(jsonStr), k);
    var mLimbs = bytesToLimbs(em);
    var nLimbs = bytesToLimbs(modBytes);
    var cLimbs = modPowLimbs(mLimbs, expBytes, nLimbs);
    var cBytes = limbsToFixedBytes(cLimbs, k);
    return bytesToBase64(cBytes);
  }

  function encryptWithWebCrypto(keyInfo, jsonStr, callback) {
    var spki = base64ToBytes(keyInfo.publicKey);
    global.crypto.subtle.importKey(
      'spki',
      spki.buffer,
      { name: 'RSA-OAEP', hash: 'SHA-256' },
      false,
      ['encrypt']
    ).then(function (cryptoKey) {
      var plain = new Uint8Array(utf8Bytes(jsonStr));
      return global.crypto.subtle.encrypt({ name: 'RSA-OAEP' }, cryptoKey, plain.buffer);
    }).then(function (cipherBuf) {
      callback(null, bytesToBase64(new Uint8Array(cipherBuf)));
    }).catch(function (err) {
      callback(err, null);
    });
  }

  function encryptLoginPayload(payloadObj, callback) {
    fetchPublicKey(function (err, keyInfo) {
      if (err || !keyInfo) {
        callback(payloadObj);
        return;
      }
      var jsonStr = JSON.stringify(payloadObj);
      if (global.crypto && global.crypto.subtle && typeof Promise !== 'undefined') {
        encryptWithWebCrypto(keyInfo, jsonStr, function (wcErr, b64) {
          if (!wcErr && b64) {
            callback({
              encryptedPayload: b64,
              printerIp: payloadObj.printerIp || null,
              printerCode: payloadObj.printerCode || null
            });
          } else {
            try {
              var fb = encryptWithPureJs(keyInfo, jsonStr);
              callback({
                encryptedPayload: fb,
                printerIp: payloadObj.printerIp || null,
                printerCode: payloadObj.printerCode || null
              });
            } catch (e2) {
              callback(payloadObj);
            }
          }
        });
      } else {
        try {
          var b64Js = encryptWithPureJs(keyInfo, jsonStr);
          callback({
            encryptedPayload: b64Js,
            printerIp: payloadObj.printerIp || null,
            printerCode: payloadObj.printerCode || null
          });
        } catch (e) {
          callback(payloadObj);
        }
      }
    });
  }

  global.NexPrintLoginCrypto = {
    encryptLoginPayload: encryptLoginPayload,
    clearCachedKey: function () { cachedKeyInfo = null; }
  };
})(window);
