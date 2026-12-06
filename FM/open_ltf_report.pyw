"""Open an offline LTF report with the absolute folder selected by Windows."""
import argparse
import base64
import gzip
import json
import os
from pathlib import Path
import tempfile
import tkinter as tk
from tkinter import filedialog, messagebox
import webbrowser


def make_report(folder):
    folder = Path(folder).resolve(strict=True)
    if not folder.is_dir():
        raise ValueError("Please choose a folder.")
    template = Path(__file__).with_name("LTF Report.html").read_text(encoding="utf-8")
    slot = '<script type="application/json" id="nativeLogBundle">null</script>'
    if template.count(slot) != 1:
        raise ValueError("The LTF Report.html beside this opener needs to be updated.")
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
                files.append([path.relative_to(folder).as_posix(),
                              base64.b64encode(gzip.compress(data, compresslevel=1)).decode("ascii")])
    events = {b'"camera_zoom_command"', b'"camera_zoom_ack"', b'"camera_zoom_command_error"', b'"camera_zoom_skipped"'}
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
                row = {k: event[k] for k in ("event", "method", "requestedCcapi", "elapsedMs", "wallTimeMs", "trackingPressMs") if k in event}
                if isinstance(event.get("decision"), dict):
                    row["decision"] = {"limitedOpticalZoom": event["decision"].get("limitedOpticalZoom")}
                row["originalLine"] = i
                rows.append(json.dumps(row, separators=(",", ":")))
        if rows:
            compact = gzip.compress("\n".join(rows).encode(), compresslevel=1)
            files.append([os.path.relpath(path, folder).replace(os.sep, "/"), base64.b64encode(compact).decode("ascii")])
    data = json.dumps({"path": str(folder), "files": files}, ensure_ascii=True).replace("<", r"\u003c")
    # Keep each open window independent. Write only to the current user's temp directory.
    with tempfile.NamedTemporaryFile(prefix="LTF Report ", suffix=".html", delete=False,
                                     mode="w", encoding="utf-8") as f:
        f.write(template.replace(slot, slot.replace(">null<", ">" + data + "<")))
    return Path(f.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", nargs="?")
    args = parser.parse_args()
    win = tk.Tk()
    win.withdraw()
    try:
        folder = args.folder or filedialog.askdirectory(parent=win, title="Open LTF logs folder", mustexist=True)
        if folder:
            webbrowser.open(make_report(folder).as_uri())
    except (OSError, ValueError) as err:
        messagebox.showerror("LTF Report", str(err), parent=win)
    finally:
        win.destroy()
