"""
Egyszerű helyi HTTP szerver a Mondeo SYNC Launcher OTA frissítés teszteléséhez.

Használat:
    python tools/serve_update.py

A script a dist/ mappát szolgálja ki a 8000-es porton.
A fejegységen (azonos Wi-Fi / telefon hotspot) a Beállítások -> Frissítés -> Frissítési forrás
mezőbe írd be a kiírt http://<IP>:8000/version.json címet!
"""

import functools
import http.server
import os
import socket
import socketserver

PORT = 8000
ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "dist"))


def get_lan_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except OSError:
        return "127.0.0.1"


def main():
    if not os.path.isdir(ROOT_DIR):
        os.makedirs(ROOT_DIR, exist_ok=True)
    ip = get_lan_ip()
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=ROOT_DIR)
    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.TCPServer(("0.0.0.0", PORT), handler) as httpd:
        print("=== Mondeo SYNC Launcher OTA frissítő szerver ===")
        print(f"Kiszolgált mappa : {ROOT_DIR}")
        print(f"Beírandó URL     : http://{ip}:{PORT}/version.json")
        print("Leállítás: Ctrl+C")
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\nSzerver leállítva.")


if __name__ == "__main__":
    main()
