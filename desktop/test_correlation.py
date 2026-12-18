from pathlib import Path
import tempfile
import share

with tempfile.TemporaryDirectory() as root:
    directory = Path(root)
    session = "0123456789abcdef" * 2
    marker = directory / "diagnostic-id"
    for invalid in ["", session.upper(), session + "\n", session + ";secret"]:
        share.write_correlation(directory, invalid)
        assert not marker.exists()
    share.write_correlation(directory, session)
    assert marker.read_bytes() == session.encode() and marker.stat().st_mode & 0o777 == 0o600
    # Simulate a failed exclusive write. The request must continue unaffected.
    share.write_correlation(directory, "0"*32)
    assert marker.read_bytes() == session.encode()
