#!/usr/bin/env python3
"""Forward 127.0.0.1:5556 to the frame's adb port, for Macs where adb cannot reach the frame directly.

On some Macs `adb connect <frame-ip>:5555` fails with "No route to host" although ping and nc work. Connecting adb to a
local port that this script forwards to the frame gets around that.

    python3 -I tools/adb-relay.py <frame-ip> [frame-port] [local-port]

Normally you do not run this by hand: tools/frame-adb.sh starts it when it is not already running.
"""
import socket
import sys
import threading

frame_ip = sys.argv[1]
frame_port = int(sys.argv[2]) if len(sys.argv) > 2 else 5555
local_port = int(sys.argv[3]) if len(sys.argv) > 3 else 5556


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
while True:
    client, _ = server.accept()
    try:
        upstream = socket.create_connection((frame_ip, frame_port), timeout=10)
    except OSError:
        client.close()
        continue
    threading.Thread(target=pipe, args=(client, upstream), daemon=True).start()
    threading.Thread(target=pipe, args=(upstream, client), daemon=True).start()
