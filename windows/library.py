"""Listing and exporting saved WAV files."""

from itertools import count
from shutil import copyfileobj


def list_recordings(folders):
    found = {}
    inaccessible = []
    for folder in folders:
        try:
            for file in folder.iterdir():
                if file.suffix.lower() != ".wav":
                    continue
                try:
                    if file.is_file():
                        found[file] = file.stat().st_mtime
                except OSError:
                    continue
        except FileNotFoundError:
            continue
        except OSError:
            inaccessible.append(folder)
    return sorted(found.items(), key=lambda entry: (entry[1], entry[0].name), reverse=True), inaccessible


def export_recording(source, folder):
    """Copy one recording under an available name and remove incomplete copies."""
    with source.open("rb") as data:
        for sequence in count(1):
            filename = source.name if sequence == 1 else f"{source.stem} ({sequence}){source.suffix}"
            destination = folder / filename
            try:
                output = destination.open("xb")
            except FileExistsError:
                continue
            try:
                with output:
                    copyfileobj(data, output)
            except OSError:
                destination.unlink(missing_ok=True)
                raise
            return destination
