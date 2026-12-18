# Testing

```
./gradlew :officecanvas:testDebugUnitTest
```

The tests run on the JVM with Robolectric in `NATIVE` graphics mode, which uses the real Skia drawing code, so a test can read back the pixels a renderer produced. The default `LEGACY` mode only records draw calls and leaves bitmaps blank.

Common code is checked against the JVM it replaces: `BaseVsJdkTest` compares inflate, deflate, CRC-32, the digests and AES with the JDK's on many inputs, `ZipArchiveTest` the zip reader's entries and bytes with `ZipFile`'s, and `XmlParserTest` the XML parser's tree with the JDK's DOM, node for node, on the test documents and on edge cases (references, CDATA, line ends in attributes, UTF-16). Given a corpus, `-Pofficecanvas.xmlCorpus=<dir>,<dir>...`, both also read every document in it. `JpegTest` checks the JPEG decoder against the JDK's on images the JDK writes (baseline and progressive, color and gray) and, given `-Pofficecanvas.jpegCorpus=<dir>`, on every `.jpg` there; `JpegAndroidTest` checks it against Android's decoder on the same corpus, CMYK and YCCK included. Pictures with an ICC profile are left out of both (the reference converts their colors; the converter doesn't). On 751 JPEGs taken from 241 real PDFs the mean difference is at most 0.03 levels from the JDK's and 1.2 from Android's. `JpegEncoderTest` checks the browser's JPEG encoder against the JDK's (libjpeg's tables and chroma halving too): the JDK reads what it writes, about as close to the source and no bigger. `tools/check_wasm_when.py` looks through the common code for one shape the production Kotlin/Wasm 2.1 build miscompiles, a `when` without a subject whose branches compare different values with constants (`g == null` and then `s == "page"`): it becomes one switch on the first value's hash and traps in the browser, while the JVM and the development build are fine. Run it after changing common code. The web build has no tests of its own yet; after `./gradlew :web:site`, Node.js 22 can run its module (`import { convertPdf } from './officecanvas.mjs'`) on files.

## Test documents

Every document under `officecanvas/src/test/resources` is generated, so the repository carries no third-party content and each file's contents are known:

| File | Made by | What it covers |
|---|---|---|
| `pptx_samples/sample_deck.pptx` | `tools/make_sample_deck.py` (python-pptx) | an ordinary deck: background color, a full-width sidebar, 18 pt and 48 pt Korean titles, cards, a table, a picture at (1 in, 2 in), a dark closing slide |
| `ppt_samples/sample_deck.ppt` | LibreOffice export of the above | the same content through the binary format |
| `pptx_samples/pptx_features.pptx` | `tools/make_pptx_features.py` (python-pptx plus hand-written XML) | `.pptx` inheritance and drawing: theme style references and color modifiers, master background and placeholder position, connectors with arrowheads, preset outlines, numbering, superscript, no-wrap and shrunk text, fields, picture crop, an SVG-only icon, `mc:AlternateContent`, the default table style, a table with no style and rows shorter than their text, a hard shadow, an empty effect list, highlighted text, a turned and flipped group with a group-filled member, an extruded 3-D box, a hidden slide |
| `pptx_samples/charts.pptx` | `tools/make_chart_deck.py` (python-pptx) | one chart per slide: clustered columns with value labels, a fixed axis, gridlines, a legend and a title; stacked bars; a line with markers; a pie with a point color and percent labels; a doughnut |
| `pptx_samples/feature_test.pptx`, `ppt_samples/feature_test.ppt` | `tools/make_feature_deck.py` | one slide per `.ppt` feature: numbering, freeform and preset outlines, gradients, cropping, TIFF, sub/superscript, monospace text, a hyperlink |
| `hwpx_samples/sample.hwpx` | `tools/make_sample_hwpx.py` | three A4 pages of Korean text with headings and a table, with line positions computed the way Hangul saves them; a header with a tab and the page number field, a page number, a floating text box, a line, a cropped picture, a first page hiding its page number, numbering starting over on the last page, numbered and bulleted paragraphs, and an equation in a line of text |
| `hwp_samples/sample.hwp` | `tools/make_sample_hwp.py` (records and the OLE2 container written directly) | the same text as a binary `.hwp`, plus a styled centered title, a filled and vertically centered table cell, a cropped picture, a header with a tab and the page number field, a page number with side characters, a floating text box, a line, a page-break flag, numbered and bulleted paragraphs, an equation in a line of text, a cell that leaves its margins to the table, a first page hiding its page number, and numbering starting over on the last page |
| `hwp_samples/sample_hwpml.hwp` | `tools/make_sample_hwpml.py` | an HWPML (XML) `.hwp` with no saved layout: a centered bold title, a long Korean and English paragraph to wrap, a forced line break, a table in the text with a thin empty spacer row, a table placed by offsets from the page corner, a page break, and paragraphs running over a page |
| `docx_samples/sample.docx` | `tools/make_sample_docx.py` (python-docx) | a Word document laid out here: a title and headings in built-in styles, a long paragraph to wrap, bold, italic and colored runs, numbered and bulleted lists, a right tab stop, a paragraph border and shading, 1.5-line spacing, Korean text, a "Table Grid" table with merged and shaded cells, an inline picture, a heading kept with it onto the next page, a page break, and a header and a footer with a PAGE field |
| `docx_samples/features.docx` | `tools/make_features_docx.py` (XML written directly) | what python-docx can't write: a picture floating at the page's top right, one the text wraps, a text box in `mc:AlternateContent` with its VML fallback, a group of two shapes, an older VML text box, equations (inline and displayed), two footnotes and an endnote, a title page header, page borders, and a landscape section that keeps the header and restarts page numbers at 10 |
| `pdf_samples/sample.pdf`, `features.pdf` | LibreOffice's PDF export of the two Word samples | PDF reading and conversion: embedded subset fonts (Hangul through ToUnicode), headers and footers, a ruled table with merged and shaded cells, a shaded paragraph, a picture |
| `pdf_samples/sample_aes256.pdf`, `sample_rc4.pdf`, `sample_locked.pdf` | `tools/make_pdf_fixtures.py` (PyMuPDF) | the same file encrypted with AES-256 and RC4 under an owner password only, and one that needs a password to open |
| `pdf_samples/layout.pdf` | `tools/make_pdf_layout.py` (PyMuPDF) | what layout analysis finds hard: two justified columns sharing baselines across a 1.2 em gutter, three pictures in a row that touch, a soft shadow, a chart's empty grid with a legend, a right tab stop, all in standard 14 fonts without `/Widths` |
| `pdf_samples/tables.pdf` | `tools/make_pdf_tables.py` (PyMuPDF) | tables with no rules down: three columns with a rule under the heading and a cell wrapped onto two lines, two columns under a rule; and a bulleted list ending at a rule, pairs of words with no rule, which stay text |
| `emf_samples/shapes.emf` | LibreOffice export of an SVG from `tools/make_small_fixtures.py` | paths, polygons, pens and brushes |
| `tiff_samples/*.tif` | `tools/make_small_fixtures.py` (Pillow) | the same image in each compression and color layout the decoder supports |

Regenerate them all with:

```
SOFFICE=/path/to/soffice tools/build_fixtures.sh
```

It needs python-pptx, Pillow and lxml, and LibreOffice for the `.pptx` → `.ppt` and SVG → EMF steps.

The Hangul generators lay text out with fixed metrics instead of a real layout engine, so they exercise the parsers' reading of saved line positions, page breaks and margins, but not Hangul's own layout decisions. Neither file has been opened in Hangul; `sample.hwp` reads with olefile and `tools/hwpdump.py`, but LibreOffice's H2Orestart filter refuses it, so it may lack records that filter expects.

## Hostile input

`MaliciousInputTest` feeds crafted inputs, each a few bytes to about a megabyte, that once crashed, hung or exhausted memory: OLE2 headers with absurd FAT sizes and looping chains, a negative count in a PPT9 atom, a WMF record whose length wraps to zero, EMF and TIFF counts in the billions, SVG nested 10,000 deep, a PNG of 100,000 x 4,000 pixels, an HWPX table declaring 50,000 x 50,000 cells, HWP records nested 1,000 deep or claiming 2 GB, an HWP table declaring 65,535 x 65,535 cells, HWP drawing groups nested 1,000 deep and a polygon claiming two billion points with infinite matrices, HWPX drawing containers nested 5,000 deep and a polygon of 100,000 points with a relative width in the billions, random bytes as HWP streams, one slide listed 50,000 times, a chart claiming two billion points in a thousand series, and parts with a DTD. Each must finish within seconds on a thread with a 1 MB stack, and anything thrown out of `OfficeCanvas.render` must be an `OfficeCanvasException`. Each file that renders is also opened with `OfficeCanvas.open` and the middle of its first pages drawn at 8x, under the same rules.

`OfficeDocumentTest` checks drawing pages at any size: a page drawn with `drawPage` at the size `render` gives matches `render` for each format's fixture, a region drawn at 4x matches that part of the whole page at 4x, a zero-width and a 0.25 pt line stay one to a few device pixels thick at 40x and 80x, the edges of a justified line and of wrapped slide text scale with the zoom (to a pixel of the 1x image, and to two pixels between 6x and 12x), and decoded pictures stay within the cache's bound and are recycled on `close`.

`PdfMaliciousInputTest` does the same for `PdfConverter`: reference loops, a page tree holding itself, a broken and a self-referencing cross-reference, arrays and dictionaries nested 100,000 deep, a form that draws itself, a 300 MB decompression bomb, absurd page sizes, lengths and counts, three million glyphs and a million path operators, a CMap of 100 full-range mappings, and broken encryption dictionaries; each file must convert (or be refused as `OfficeCanvasException`) to every format.

`PdfLimitsTest` holds files built to make reading slow or large: a font's cmap repeating one huge range, a ToUnicode CMap of 200,000 ranges, a million codespace ranges, fax data coding a row a bit, PNG predictor rows 64 MB long named a thousand times, a 60 MB form drawn sixteen times, a picture drawn sixteen times (decoded once), a ruled grid of 100,000 cells, letters scattered one per line over a large page, a picture placed a hundred times (stored once), and JPEG data with another file after it. Each must finish within seconds.

Beyond those, `FuzzTool` renders randomly damaged copies of the sample documents (bytes changed, flipped or copied from elsewhere; for `.pptx` and `.hwpx` one XML part is damaged and the zip packed again, so the damage reaches the parser instead of stopping at a checksum) and reports any copy that hangs for 30 seconds, throws anything but `OfficeCanvasException`, or takes over 5 seconds, keeping it under `officecanvas/build/fuzz`:

```
./gradlew :officecanvas:testDebugUnitTest --tests '*FuzzTool*' -Pofficecanvas.fuzz=1000 -Pofficecanvas.fuzzSeed=1
```

About 15,000 damaged copies over four seeds found nothing to report; once fonts were loaded, the slowest took 0.4 s. `FuzzTool.fuzzPdf` does the same for `PdfConverter` with the PDF samples, converting each damaged copy to DOCX, HWPX and HWP in turn; about 2,000 copies found nothing to report.

`SafeXmlTest` checks that a part with a DTD (in UTF-8 or UTF-16) and broken XML come back as nothing rather than an exception. The readers no longer use the platform's XML parser, whose hardening options once differed between the JDK and Android (Android's rejected them all, and every part failed to parse on devices while the tests passed).

## Rendering on a device

Robolectric draws with the JVM's Skia, but a device has its own fonts (Hangul comes from the system's Noto CJK), text shaping and memory limits. `DeviceRenderTool` (in `androidTest`) renders documents on a connected device or emulator and writes the pages as PNGs:

```
ANDROID_SERIAL=emulator-5554 tools/device_render.sh outdir doc.hwp deck.pptx ...
```

The script installs the test APK, pushes the documents into its external files directory, runs the tool and pulls `outdir/<name>/ours_N.png` back, with each document's render time (not counting saving the PNGs) in `outdir/TIMES`. The tool is skipped when given nothing to render, so `connectedAndroidTest` stays a no-op. On an Android 14 x86_64 emulator (software rendering), a 75-slide `.ppt` lecture takes about 8 s and a 68-page `.hwp` about 6 s.

## Comparing against LibreOffice

```
SOFFICE=/path/to/soffice tools/compare.sh path/to/deck.ppt [outdir]
```

This renders the document with OfficeCanvas (through the `RenderFileTool` test, which runs only when given `-Pofficecanvas.input`) and with LibreOffice at the same size, then prints:

- a per-page difference score, worst first, and writes side-by-side sheets (OfficeCanvas left, LibreOffice right) with `compare_render.py`
- for slide decks, how far each text line's baseline is from the same line in LibreOffice's PDF, in points, with `compare_baselines.py`

For `.hwp` and `.hwpx`, LibreOffice needs the H2Orestart import filter; set `LO_PROFILE` to the LibreOffice user profile it is installed in. That filter lays text out again instead of using Hangul's saved line positions, so expect differences in line breaks even where OfficeCanvas follows Hangul.

Compare at the size the library renders by default (1600 px). At much smaller sizes pixel rounding dominates the numbers, and shrink-on-overflow can trigger where it shouldn't.

On the generated sample deck, every baseline is within 0.6 pt of LibreOffice's. On a real 75-slide `.ppt` lecture deck, 64 slides have every baseline within 6 pt; most of the rest are text shrunk to fit, where the renderer follows PowerPoint's steps (see FORMAT_NOTES) and LibreOffice its own, or differ by a few points in regions with many empty lines.

For `.docx`, on 80 real documents (1,733 pages as LibreOffice lays them out) the page count matches LibreOffice's in 45 and is within 10 % in 71; on the 65 Hangul documents exported to `.docx` by LibreOffice (floating text boxes, pictures and equations), in 31 and 59; the rest are mostly tables of narrow cells in Hangul fonts the reference doesn't have, whose row heights depend on those fonts' line heights.

For Word and Hangul conversion, `DocConversionTest` converts the sample documents into each format and reads them back with this library's readers (text in order, a page the document broke starting a page, a Word file's pages kept within one when made into a Hangul file and laid out again, Hangul's lines rejoined with their spaces, a line the text broke kept in its paragraph, a table three pages long one table again). `HwpxLayoutTest` reads a hand-made `.hwpx` saved without its lines: lines that fit at the paragraph's indent and spacing, pages broken where the body is full and where a paragraph asks, a table placed from its paragraph taking its room in the flow. `DocConvertTool` converts a directory of `.docx`, `.hwpx` and `.hwp` files (`-Pofficecanvas.format=docx`, `hwpx` or `hwp`) and writes, beside each, the source as read (`<name>.src.json`: paragraphs and tables' cell texts) to score the result against: on 69 real Hangul documents (449 pages) converted to Word, 99.8 % of the text in order, 98.1 % of paragraphs whole and 97.8 % of tables matched, at 37 ms a page; on 81 real Word documents converted to HWPX (scored against the `.docx` itself), 99.7 %, 99.7 % and 98.3 %, at 14 ms a page. Those files read back with this library's own readers, which lay them out as they save no lines (scored the same way, against the `.docx`): as HWP, 99.4 % of the text in order, 99.2 % of paragraphs whole and 98.0 % of tables, with 1,627 pages against the sources' 1,655, the same count in 58 of the 81 and within 10 % in all; as HWPX, 99.4 %, 99.2 % and 98.0 %, with 1,620 pages, the same count in 55 and within 10 % in all. Reading them takes about 14 ms a page. (LibreOffice gives the HWPX files more pages than the HWP ones, setting extra room after tables; its HWP pages are close to the sources'.) Laid out by LibreOffice (with H2Orestart for Hangul), 54 of the 69 Word files have the source's page count and 67 are within 10 %; of 80 Word documents converted to HWP, 40 have LibreOffice's page count for the source and 68 are within 10 % (1,733 pages in all, against 1,736).

For PDF conversion, `PdfConvertTool` converts a PDF or a directory of them (`-Pofficecanvas.input=<pdf or dir> -Pofficecanvas.output=<dir>`, and `-Pofficecanvas.format=hwpx` or `hwp` for the Hangul formats) and writes the time each took (under Robolectric's native graphics, as drawings and CMYK JPEG are drawn with Android's), and `PdfTextTool` writes the text read from each page, for comparing with another reader such as PyMuPDF. Laying the converted `.docx` out again with LibreOffice and comparing it with the PDF's own pages (the same scores as above) gives, on 80 PDFs LibreOffice exported from real Word documents (1,733 pages), the same page count in all 80 and a mean score of 1.9; on 241 real PDFs of every kind (4,026 pages), the same page count in 227, within 10 % in 234, and a mean score of 4.05. A held-out set, 105 Hangul and PowerPoint files exported to PDF by LibreOffice and never looked at while tuning (1,464 pages), checks that changes carry over to documents they weren't made for: the same page count in 93 and a mean score of 3.0. Every HWPX is checked to be well-formed XML with `mimetype` first, every HWP to parse with pyhwp (`hwp5proc`), and one in eight of each opened in LibreOffice with H2Orestart, which fails on a whole file over a single bad position (a picture 1 unit off the paper, a table left of its cell). A page that overflows by a line costs a page, since each PDF page starts a new one; most of those left are designed pages (brochures, slides, posters) and scans.

For `.pptx`, `RenderFileTool` also accepts a directory (`-Pofficecanvas.input=<dir>`) and renders every document in it into its own subdirectory, which makes it practical to score a whole set of decks after each change. On 34 real decks (447 slides) the mean difference score is 1.8; the largest remaining differences are 3-D perspective and Hangul set in different fallback fonts.

## Writing PDFs

`PdfExportTest` writes each fixture as a PDF and reads it back with this library's own PDF reader: a page for a page, each the document's size, the text in order, a ligature's letters apart, text where the canvas drew it, and a glyph or picture drawn twice written once. `PdfExportTool` writes documents as PDFs for looking at outside the tests (`-Pofficecanvas.input=<file or dir> -Pofficecanvas.output=<dir>`, times in `TIMES`).

On 35 real documents (10 `.hwp`, 5 `.ppt`, 10 `.pptx`, 10 `.docx`; 592 pages, 17 s together on a desktop JVM) every PDF passes `qpdf --check`, and each page drawn by MuPDF was compared with the bitmap the renderer draws at 800 px, both blurred by 2 px so that the two rasterizers' anti-aliasing doesn't count: 0.24 % of pixels differ by more than 40 on average, 2.9 % on the worst page. What differs is thin rules, which the bitmap widens to a whole pixel and the PDF keeps at their width. The 25 of them that LibreOffice also exported come to 27.8 MB against LibreOffice's 28.0 MB: the long Hangul documents less than half, slides with many pictures up to 1.5 times, since a picture drawn far smaller than its file is decoded and written again (a screenshot losslessly unless JPEG is a third of the size, where LibreOffice uses JPEG), while a JPEG drawn about its own size goes in as the file itself.

In the browser (`DocumentConverter.toPdf`), `WebPdfTest` runs the same path on the JVM with AWT standing in for the browser's canvas: glyphs drawn large and traced keep to the font's own outlines (fewer than 2 % of a glyph's pixels differ, filled at a thousandth of an em), PNG (every color type and depth, interlaced or not), BMP (1 to 32 bits, run-length and bit fields) and GIF decode as ImageIO decodes them, and the fixtures come out a page for a page with their text readable. In headless Chrome, 25 real documents (10 `.hwp`, 5 `.hwpx`, 10 `.docx`; 116 pages, about 1.8 s a document) all convert with the page count the Android renderer gives and pass `qpdf --check`; compared as above with the Android bitmaps, 0.7 % of pixels differ on average, at most 2.4 % on a Hangul page. Word pages differ more where the browser's Korean font is wider than Android's and lines break elsewhere, since Word is laid out with the fonts it is drawn in.

## Looking inside a file

- `tools/pptdump.py deck.ppt [slide]`: each slide's shapes with their type, FOPT properties (including the sizes of complex ones), picture types and PPT9 tags.
- `tools/hwpdump.py doc.hwp [docinfo | section N] [max]`: the records of a `.hwp` stream, with text, line positions, character runs, control ids and page definitions decoded.
- `tools/wmfdump.py deck.ppt <pib> [max]`: the records of one embedded WMF or EMF picture, by its 1-based index in the picture store.
- `.pptx` and `.hwpx` are zip files; unzip them and read the XML.
