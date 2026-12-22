"""HTTP proxy with an adjustable speed limit (kbps in the file `limit`, 0 = no limit), for testing slow internet."""
import socket, threading, time
from urllib.parse import urlsplit

lock, free_at = threading.Lock(), [0.0]


def limit():
    try:
        return int(open("limit").read())
    except (OSError, ValueError):
        return 0


def pace(n):
    kbps = limit()
    if kbps <= 0:
        return
    with lock:
        now = time.time()
        free_at[0] = max(free_at[0], now) + n * 8 / (kbps * 1000)
        wait = free_at[0] - now
    time.sleep(wait)


def pump(src, dst, slow):
    try:
        while data := src.recv(8192):
            if slow:
                pace(len(data))
            dst.sendall(data)
    except OSError:
        pass
    for s in (src, dst):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


def serve(client):
    try:
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = client.recv(8192)
            if not chunk:
                return client.close()
            head += chunk
        top, rest = head.split(b"\r\n\r\n", 1)
        lines = top.decode("latin1").split("\r\n")
        method, target, version = lines[0].split(" ", 2)
        if method == "CONNECT":
            host, port = target.rsplit(":", 1)
            up = socket.create_connection((host, int(port)), 15)
            client.sendall(b"HTTP/1.1 200 OK\r\n\r\n")
            up.sendall(rest)
        else:
            u = urlsplit(target)
            up = socket.create_connection((u.hostname, u.port or 80), 15)
            path = (u.path or "/") + ("?" + u.query if u.query else "")
            keep = [l for l in lines[1:] if not l.lower().startswith(("connection:", "proxy-connection:"))]
            up.sendall(("\r\n".join([f"{method} {path} {version}", *keep, "Connection: close"]) + "\r\n\r\n").encode("latin1") + rest)
        up.settimeout(None)
        threading.Thread(target=pump, args=(client, up, False), daemon=True).start()
        pump(up, client, True)
    except (OSError, ValueError):
        client.close()


server = socket.create_server(("127.0.0.1", 8899), backlog=128)
while True:
    threading.Thread(target=serve, args=(server.accept()[0],), daemon=True).start()
