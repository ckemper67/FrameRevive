# HTTPS management pairing (0.5.8)

The management listener now accepts TLS 1.2 with authenticated ECDHE_RSA/AES-GCM only. It has no HTTP fallback. The old bearer key rotates once on the first 0.5.8 startup; replace your old bookmark with the new HTTPS link shown on the frame. App upgrades preserve the device certificate and key. Uninstalling/resetting the app loses that identity and requires new pairing.

## Importing the certificate on macOS or iOS

The certificate is self-signed for the frame's own hostname, so trust is granted per computer or phone:

- **macOS:** double-click `framerevive-controls.pem` to add it to Keychain Access, open the certificate,
  expand **Trust**, set "When using this certificate" to **Always Trust** and authenticate. For scripts,
  skip the keychain entirely: `curl --cacert framerevive-controls.pem https://<frame-host>:8765/`.
- **iOS/iPadOS:** AirDrop or email the `.pem`, install the downloaded profile under
  Settings → General → VPN & Device Management, then enable full trust under
  Settings → General → About → Certificate Trust Settings.

## Trusting the frame on an Android phone

Chrome warns that the connection is not private the first time, because the frame signs its own certificate. Check that the address is your frame's, then choose **Advanced** and **Proceed to ... (unsafe)**; Chrome remembers that choice for a while and then asks again. Installing the certificate is optional; it stops the warning for good:

1. On the frame, tap the slideshow with the Bluetooth mouse and read its certificate fingerprint.
2. On the phone, open the controls page, go to Advanced, and under "HTTPS pairing & network help" tap **Download certificate**. This saves `framerevive-controls.crt`. The file comes over the connection you have not verified yet, which is why the next steps check the fingerprint before anything is trusted.
3. In Settings, search for "certificate" and choose **Install a certificate** (on many phones under Security & privacy, More security settings, Encryption & credentials), then **CA certificate**, accept the warning, and pick the downloaded file. Android may ask you to set a screen lock first.
4. In Encryption & credentials, **User credentials**, tap the certificate and check that its SHA-256 fingerprint matches the one on the frame. If it does not, remove it.
5. Reopen the controls link in Chrome.

Android shows a note that your network may be monitored for any certificate you install yourself. The certificate is only valid for this frame's own address. The menu names differ between phone makers; searching Settings for "certificate" finds the right screen. `GET /?key=...&cert=1` serves the certificate (it is public) and needs the same key as the page.

## Removing the certificate on another machine

Each machine keeps its own copy, so removing it is per machine. Compare the SHA-256 fingerprint with the one
the frame currently shows: anything else named `framerevive-*` is stale from an earlier identity.

- **macOS:** `./tools/remove-frame-cert.sh` lists every certificate whose name matches; add `--all --yes` to
  delete them from the login keychain, or `--sha1 <HASH> --yes` for one. Deleting the certificate also removes
  its Always Trust setting. System-keychain copies need `sudo security delete-certificate -Z <HASH>
  /Library/Keychains/System.keychain`. Quit and reopen Safari/Chrome afterwards.
- **Windows:** `certutil -user -store Root | findstr /i framerevive` lists them, `certutil -user -delstore
  Root "<SHA1 without spaces>"` removes one from your user store, and the same without `-user` from an
  elevated prompt for the machine store. The Windows installer prints the matching removal command when it
  imports the certificate.
- **iOS/iPadOS:** Settings → General → VPN & Device Management → tap the installed profile → Remove Profile.
  The entry in Certificate Trust Settings disappears with it.
- **Firefox (any OS):** Settings → Privacy & Security → Certificates → View Certificates → Authorities →
  select the entry → Delete or Distrust.
- **Linux:** `sudo rm /usr/local/share/ca-certificates/framerevive.crt && sudo update-ca-certificates --fresh`;
  for Chromium's NSS store, `certutil -d sql:$HOME/.pki/nssdb -D -n framerevive`.
- **Android:** Settings → Security → Encryption & credentials → User credentials → select the CA → Remove.

The validity dates use UTCTime, as RFC 5280 requires for years 1950-2049. Builds before 0.5.25 emitted
GeneralizedTime for those dates, which strict validators rejected with "format error in certificate's
notBefore field" even after the certificate was trusted; the identity rotates once on upgrade because the
keystore alias changed.

## Establish trust before sending credentials

Tap the slideshow for controls using your paired Bluetooth mouse. Read the new HTTPS link and certificate SHA-256 fingerprint directly from the frame. On a browser's first certificate warning, inspect the certificate and compare its SHA-256 fingerprint with the frame before creating a site exception. If the browser does not support inspecting and remembering a verified exception, use the USB certificate setup on Windows. Do not blindly bypass warnings or use an HTTP download to obtain a trusted certificate.

The Windows installer obtains `management-cert.der` over authorized ADB and saves it as `local/frame-management.cer`. It prints the SHA-256 fingerprint for comparison with the frame and asks you to type `TRUST` before importing this device certificate into your Windows user's trusted root store. This grants trust to a certificate for this device; do it only on your own trusted computer. It prints the command to remove the certificate later. Declining leaves browser pairing manual. This is per browser/device; installing a Windows certificate does not automatically pair your phone.

The certificate includes the persistent `framerevive-xxxxxxxx.local` hostname, localhost, 127.0.0.1, and the frame's IP at certificate creation. Use the hostname for Wi-Fi and `https://127.0.0.1:18765/` for the installer's authorized USB forwarding. A later IP address may not match the certificate: use the stable hostname or USB, rather than ignoring a name mismatch. Networks without mDNS may require hostname/DNS configuration. Do not regenerate certificates merely because the IP changes.

## After upgrading through the old webpage

Android still requires installation approval on the frame. Once 0.5.8 starts, the old page disconnects. Read and verify the new HTTPS address and fingerprint on the frame, or reconnect USB and run the new installer. No HTTP redirect is provided because that would put the new key back on an unencrypted connection. Existing photos, album selection and schedule remain in app data.

Keep the full controls URL, album link and exported cookies private. Do not expose TCP 8765 to the internet. HTTPS protects transit after correct pairing; it does not repair unsupported Android/Lenovo firmware or protect a compromised client computer. Shared-album mode avoids account-cookie imports.

Request handling has four bounded slots, five seconds total for TLS handshake and headers, a 32 KiB total header budget, and two minutes maximum for an authenticated body/response. Slow clients are closed and overload is rejected; callbacks remain serialized. These limits deliberately reject incomplete uploads on very slow networks.
