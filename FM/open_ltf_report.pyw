"""Open an offline LTF report with the absolute folder selected by Windows."""
import argparse
import base64
import gzip
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import tkinter as tk
from tkinter import filedialog, messagebox
import webbrowser
import winreg


PHONE_FOLDER = r"This PC\Galaxy A54 5G\Internal storage\Download\FM\logs\LTF"
PROTOCOL_KEY = r"Software\Classes\fm-ltf-report"


def register_phone_link():
    # This URL can only open the newest LTF report. No URL arguments are executed.
    command = subprocess.list2cmdline([
        str(Path(sys.executable).with_name("pythonw.exe")),
        str(Path(__file__).resolve()), "--newest-phone",
    ])
    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, PROTOCOL_KEY) as key:
        winreg.SetValueEx(key, "", 0, winreg.REG_SZ, "URL:FM LTF Report")
        winreg.SetValueEx(key, "URL Protocol", 0, winreg.REG_SZ, "")
        with winreg.CreateKey(key, r"shell\open\command") as action:
            winreg.SetValueEx(action, "", 0, winreg.REG_SZ, command)


def packed_log(data):
    return base64.b64encode(gzip.compress(data, compresslevel=1)).decode("ascii")


def newest_phone_report():
    with tempfile.TemporaryDirectory(prefix="FM newest LTF ") as folder:
        script = Path(__file__).with_name("read_newest_ltf.ps1")
        result = subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-STA", "-ExecutionPolicy",
             "RemoteSigned", "-File", str(script), "-Destination", folder],
            capture_output=True, text=True, errors="replace", creationflags=subprocess.CREATE_NO_WINDOW,
        )
        if result.returncode:
            message = result.stderr.strip().splitlines()
            raise ValueError(message[0] if message else "Windows could not read the LTF logs on the phone.")
        (log,) = Path(folder).glob("*.jsonl")
        return save_report(PHONE_FOLDER, [[log.name, packed_log(log.read_bytes())]],
                           label="Newest phone log · " + log.name)


def make_report(folder):
    folder = Path(folder).resolve(strict=True)
    if not folder.is_dir():
        raise ValueError("Please choose a folder.")
    files = []
    canon = set()
    # Android saves Canon logs beside the LTF subfolder.
    if folder.name.lower() == "ltf" and folder.parent.name.lower() == "logs":
        canon.update(folder.parent.glob("FM-Canon-*.jsonl"))
    for root, _, names in os.walk(folder):
        for name in sorted(names):
            if not name.lower().endswith(".jsonl"):
                continue
            path = Path(root, name)
            if name.lower().startswith("fm-canon-"):
                canon.add(path)
                continue
            data = path.read_bytes()
            if b'"ltf_start"' in data or b'"ltf_replay_start"' in data:
                files.append([path.relative_to(folder).as_posix(), packed_log(data)])
    events = {b'"camera_zoom_command"', b'"camera_zoom_ack"', b'"camera_zoom_command_error"', b'"camera_zoom_skipped"',
              b'"camera_zoom_response"', b'"camera_tracking_requested"', b'"camera_tracking_ended"'}
    for path in sorted(canon):
        rows = []
        with path.open("rb") as stream:
            for i, raw in enumerate(stream, 1):
                if not any(k in raw for k in events):
                    continue
                try:
                    event = json.loads(raw)
                except (ValueError, UnicodeError):
                    continue
                if not isinstance(event, dict):
                    continue
                row = {k: event[k] for k in ("event", "method", "requestedCcapi", "elapsedMs", "wallTimeMs",
                                             "trackingPressMs", "zoom", "opticalZoomX") if k in event}
                if isinstance(event.get("decision"), dict):
                    row["decision"] = {"limitedOpticalZoom": event["decision"].get("limitedOpticalZoom")}
                row["originalLine"] = i
                rows.append(json.dumps(row, separators=(",", ":")))
        if rows:
            compact = gzip.compress("\n".join(rows).encode(), compresslevel=1)
            files.append([os.path.relpath(path, folder).replace(os.sep, "/"), base64.b64encode(compact).decode("ascii")])
    return save_report(str(folder), files)


def save_report(path, files, label=None):
    template = Path(__file__).with_name("LTF Report.html").read_text(encoding="utf-8")
    # The cached page lives outside FM. Keep its simulator link pointing to the local design.
    simulator = Path(__file__).with_name("LTF SNAP ON GTI - Proposed Logic.html").resolve()
    template = template.replace('href="' + simulator.as_uri().split("/")[-1] + '#NS02"',
                                'href="' + simulator.as_uri() + '#NS02"')
    slot = '<script type="application/json" id="nativeLogBundle">null</script>'
    if template.count(slot) != 1:
        raise ValueError("The LTF Report.html beside this opener needs to be updated.")
    data = json.dumps({"path": path, "files": files, "label": label}, ensure_ascii=True).replace("<", r"\u003c")
    # Keep each open window independent. Write only to the current user's temp directory.
    with tempfile.NamedTemporaryFile(prefix="LTF Report ", suffix=".html", delete=False,
                                     mode="w", encoding="utf-8") as f:
        f.write(template.replace(slot, slot.replace(">null<", ">" + data + "<")))
    return Path(f.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", nargs="?")
    parser.add_argument("--newest-phone", action="store_true")
    parser.add_argument("--register-phone-link", action="store_true")
    args = parser.parse_args()
    win = tk.Tk()
    win.withdraw()
    try:
        if args.newest_phone:
            webbrowser.open(newest_phone_report().as_uri())
        else:
            register_phone_link()
            if not args.register_phone_link:
                folder = args.folder or filedialog.askdirectory(parent=win, title="Open LTF logs folder", mustexist=True)
                if folder:
                    webbrowser.open(make_report(folder).as_uri())
    except (OSError, ValueError) as err:
        messagebox.showerror("LTF Report", str(err), parent=win)
    finally:
        win.destroy()
