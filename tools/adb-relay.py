#!/usr/bin/env python3
"""Forward 127.0.0.1:5556 to the frame's adb port, for Macs where adb cannot reach the frame directly.

On some Macs `adb connect <frame-ip>:5555` fails with "No route to host" although ping and nc work. Connecting adb to a
local port that this script forwards to the frame gets around that.

    python3 -I tools/adb-relay.py <frame-ip-or-name> [frame-port] [local-port]

The target name is resolved once at start-up and reused, because a `.local` name resolves through mDNS and that lookup
is not dependable from Python: it can fail with "nodename nor servname provided" while other tools resolve the same
name fine. A failed lookup is reported on stderr and the script keeps the last good address, so one bad resolution
does not take the relay down. Give an IP address to skip name resolution entirely.

Normally you do not run this by hand: tools/frame-adb.sh starts it when it is not already running.
"""
import socket
import sys
import threading
import time

target = sys.argv[1]
frame_port = int(sys.argv[2]) if len(sys.argv) > 2 else 5555
local_port = int(sys.argv[3]) if len(sys.argv) > 3 else 5556


def log(message):
    print(message, file=sys.stderr, flush=True)


def resolve():
    """Return an address for the target, or None. Tries a few times: mDNS lookups are intermittently dead."""
    try:
        infos = socket.getaddrinfo(target, frame_port, proto=socket.IPPROTO_TCP)
    except OSError as error:
        log("cannot resolve %s: %s" % (target, error))
        return None
    if not infos:
        log("cannot resolve %s: no addresses" % target)
        return None
    return infos[0][4]


address = resolve()
if address is None:
    log("starting without a resolved address; will keep retrying")

# Remember what we last reached successfully, so a dead lookup cannot strand the relay.
last_good = None
last_try = 0.0
RETRY_SECONDS = 10


def upstream_address():
    """The address to connect to now, re-resolving at most every RETRY_SECONDS after a failure."""
    global address, last_good, last_try
    if address is not None:
        return address
    now = time.monotonic()
    if now - last_try < RETRY_SECONDS:
        return last_good
    last_try = now
    resolved = resolve()
    if resolved is not None:
        address = resolved
        log("resolved %s to %s" % (target, resolved[0]))
    return last_good


def pipe(a, b):
    try:
        while data := a.recv(65536):
            b.sendall(data)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try:
                s.close()
            except OSError:
                pass


server = socket.socket()
server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
server.bind(("127.0.0.1", local_port))  # this Mac only, never the network
server.listen(5)
log("forwarding 127.0.0.1:%d to %s:%d" % (local_port, target, frame_port))
while True:
    client, _ = server.accept()
    candidate = upstream_address()
    upstream = None
    # Try the remembered address, then the target name, then whatever resolves now.
    for host in dict.fromkeys([h for h in (
            candidate[0] if candidate else None, target) if h]):
        try:
            upstream = socket.create_connection((host, frame_port), timeout=10)
            if host != (candidate[0] if candidate else None):
                last_good = socket.getaddrinfo(host, frame_port, proto=socket.IPPROTO_TCP)[0][4]
                address = last_good
                log("reconnected to %s at %s" % (target, last_good[0]))
            break
        except OSError:
            continue
    if upstream is None:
        log("cannot reach %s:%d; is the frame awake and is %s its address?" % (target, frame_port, target))
        client.close()
        continue
    threading.Thread(target=pipe, args=(client, upstream), daemon=True).start()
    threading.Thread(target=pipe, args=(upstream, client), daemon=True).start()