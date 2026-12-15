from pathlib import Path
from datetime import datetime
from PIL import Image

# Configuration
DCIM = Path(r"E:\DCIM")
GAP = 2.0  # Seconds between separate bursts


def taken(photo):
    with Image.open(photo) as image:
        exif = image.getexif().get_ifd(34665)

        if not exif.get(36867):
            raise ValueError(f"No capture time in {photo}")

        stamp = datetime.strptime(
            exif[36867], "%Y:%m:%d %H:%M:%S"
        )

        fraction = str(exif.get(37521) or "0").strip()

        return stamp.replace(
            microsecond=int((fraction + "000000")[:6])
        )


def bursts(photos):
    groups = []

    for time, photo in sorted((taken(p), p) for p in photos):
        if not groups or (time - previous).total_seconds() > GAP:
            groups.append((time, []))

        groups[-1][1].append(photo)
        previous = time

    return groups


def main():
    folders = [
        d for d in DCIM.glob("[0-9][0-9][0-9]CANON")
        if d.is_dir()
    ]

    photos = [
        p for d in folders for p in d.iterdir()
        if p.is_file() and p.suffix.lower() in (".jpg", ".jpeg")
    ]

    if not photos:
        print(f"No loose JPEGs found under {DCIM}")
        return

    print(f"Reading timestamps from {len(photos)} photos...")

    # Continue numbering from existing burst folders
    last = max(
        (
            int(d.name.split()[1])
            for root in folders
            for d in root.glob("Burst * - *")
            if d.is_dir() and d.name.split()[1].isdigit()
        ),
        default=0
    )

    plan = []

    for n, (time, shots) in enumerate(bursts(photos), last + 1):
        folder = shots[0].parent / (
            f"Burst {n:03d} - {time:%Y-%m-%d %H-%M-%S}"
        )

        if folder.exists() or len({
            p.name.lower() for p in shots
        }) != len(shots):
            raise FileExistsError(f"Name conflict in {folder}")

        print(f"{folder}    {len(shots)} photos")
        plan.append((folder, shots))

    print(f"\nTotal: {len(photos)} photos in {len(plan)} groups")

    if input("\nType MOVE to proceed: ").strip() != "MOVE":
        print("Cancelled. Nothing moved.")
        return

    for folder, shots in plan:
        folder.mkdir()

        for src in shots:
            dst = folder / src.name

            if dst.exists():
                raise FileExistsError(dst)

            size = src.stat().st_size
            src.rename(dst)

            if dst.stat().st_size != size or src.exists():
                raise OSError(f"Check {dst}")

    print(f"\nMoved and verified {len(photos)} photos.")


if __name__ == "__main__":
    main()