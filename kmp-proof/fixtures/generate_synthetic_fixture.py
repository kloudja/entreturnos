"""Deterministically generate the tracked synthetic KMP-01 XLSX workbook (DEFLATE-compressed)."""
from pathlib import Path
from xml.sax.saxutils import escape
import zipfile


def col_name(n: int) -> str:
    return chr(ord("A") + n - 1) if n <= 26 else col_name((n - 1) // 26) + col_name((n - 1) % 26 + 1)


def col_idx(ref: str) -> int:
    total = 0
    for ch in ref:
        if ch.isalpha():
            total = total * 26 + ord(ch) - 64
        else:
            break
    return total


def row_idx(ref: str) -> int:
    return int("".join(ch for ch in ref if ch.isdigit()))


def esc_xml(value: str) -> str:
    return escape(value, {'"': "&quot;"})


def is_number(value: str) -> bool:
    try:
        float(value)
        return True
    except ValueError:
        return False


def build_parts() -> list[tuple[str, bytes]]:
    march_cells = {
        "A2": "Março 2032",
        "A3": "Profissionais",
        "A4": "Inês São João",
        "A5": "Inês São João Silva",
        "A6": "João Pedro Álvaro",
        "A8": "A - 08h15 às 12h45",
        "A9": "B - 13:30–18:00",
        "A10": "N - 23h00 às 03h00",
        "A11": "G - 01h30 às 04h00",
    }
    for day in range(1, 32):
        march_cells[f"{col_name(day + 1)}3"] = str(day)
    march_cells.update({
        "P4": "A/B",
        "Q4": "X",
        "AB4": "N",
        "AC4": "G",
        "AF4": "N",
        "P5": "A",
        "Q6": "Z",
    })

    october_cells = {
        "A2": "Outubro 2032",
        "A3": "Profissionais",
        "A4": "Ine\u0302s S. Joa\u0303o",
        "A5": "Inês São João Silva",
        "A8": "A - 08h15 às 12h45",
        "A9": "B - 13:30–18:00",
        "A10": "N - 23h00 às 03h00",
        "A11": "G - 01h30 às 04h00",
    }
    for day in range(1, 32):
        october_cells[f"{col_name(day + 1)}3"] = str(day)
    october_cells.update({
        "B4": "A",
        "AE4": "N",
        "AF4": "G",
        "B5": "B",
    })

    sheets = [
        ("Março 2032", march_cells, ["A4", "A8", "P4", "AB4"]),
        ("Outubro 2032", october_cells, ["A4", "A10", "AE4"]),
    ]

    ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    shared_strings = [cells[ref] for _, cells, shared in sheets for ref in shared]

    parts: list[tuple[str, bytes]] = []
    overrides = "".join(
        f'<Override PartName="/xl/worksheets/sheet{i + 1}.xml" '
        f'ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
        for i in range(len(sheets))
    )
    parts.append((
        "[Content_Types].xml",
        (
            '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
            '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
            '<Default Extension="xml" ContentType="application/xml"/>'
            '<Override PartName="/xl/workbook.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
            f"{overrides}</Types>"
        ).encode("utf-8"),
    ))
    parts.append((
        "_rels/.rels",
        (
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            f'<Relationship Id="rId1" Type="{rel}/officeDocument" Target="xl/workbook.xml"/>'
            "</Relationships>"
        ).encode("utf-8"),
    ))
    sheet_tags = "".join(
        f'<sheet name="{esc_xml(title)}" sheetId="{i + 1}" r:id="r{i + 1}" state="visible"/>'
        for i, (title, _, _) in enumerate(sheets)
    )
    parts.append((
        "xl/workbook.xml",
        f'<workbook xmlns="{ns}" xmlns:r="{rel}"><workbookPr date1904="0"/><sheets>{sheet_tags}</sheets></workbook>'.encode("utf-8"),
    ))
    rel_tags = "".join(
        f'<Relationship Id="r{i + 1}" Type="{rel}/worksheet" Target="worksheets/sheet{i + 1}.xml"/>'
        for i in range(len(sheets))
    )
    parts.append((
        "xl/_rels/workbook.xml.rels",
        f'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">{rel_tags}</Relationships>'.encode("utf-8"),
    ))
    sst_tags = "".join(f"<si><r><t>{esc_xml(s)}</t></r></si>" for s in shared_strings)
    parts.append((
        "xl/sharedStrings.xml",
        f'<sst xmlns="{ns}">{sst_tags}</sst>'.encode("utf-8"),
    ))
    parts.append((
        "xl/styles.xml",
        (
            f'<styleSheet xmlns="{ns}"><numFmts count="1">'
            '<numFmt numFmtId="164" formatCode="dd/mm/yyyy"/>'
            '</numFmts><cellXfs count="2"><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>'
        ).encode("utf-8"),
    ))

    shared_cursor = 0
    for i, (_, cells, shared) in enumerate(sheets):
        shared_map = {}
        for ref in shared:
            shared_map[ref] = shared_cursor
            shared_cursor += 1
        by_row: dict[int, list[tuple[str, str]]] = {}
        for ref, val in cells.items():
            by_row.setdefault(row_idx(ref), []).append((ref, val))
        rows_xml = []
        for r in sorted(by_row):
            cell_xml = []
            for ref, val in sorted(by_row[r], key=lambda item: col_idx(item[0])):
                if ref in shared_map:
                    cell_xml.append(f'<c r="{ref}" t="s"><v>{shared_map[ref]}</v></c>')
                elif is_number(val):
                    cell_xml.append(f'<c r="{ref}"><v>{val}</v></c>')
                else:
                    cell_xml.append(f'<c r="{ref}" t="inlineStr"><is><t>{esc_xml(val)}</t></is></c>')
            rows_xml.append(f'<row r="{r}">{"".join(cell_xml)}</row>')
        parts.append((
            f"xl/worksheets/sheet{i + 1}.xml",
            f'<worksheet xmlns="{ns}"><sheetData>{"".join(rows_xml)}</sheetData><mergeCells></mergeCells></worksheet>'.encode("utf-8"),
        ))
    return parts


def write_deterministic_xlsx(target: Path, parts: list[tuple[str, bytes]]) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(target, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in parts:
            info = zipfile.ZipInfo(filename=name, date_time=(2032, 3, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            zf.writestr(info, data)


def main() -> None:
    root = Path(__file__).resolve().parents[2]
    parts = build_parts()
    targets = [
        root / "kmp-proof/fixtures/escala-sintetica-kmp01.xlsx",
        root / "proof-android/src/main/assets/escala-sintetica-kmp01.xlsx",
        root / "iosApp/EntreTurnosProof/escala-sintetica-kmp01.xlsx",
    ]
    for path in targets:
        write_deterministic_xlsx(path, parts)
        print(f"Wrote {path.relative_to(root)} ({path.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
