# Architecture

```
OfficeCanvas.open(context, file) → OfficeDocument.drawPage(i, canvas)
OfficeCanvas.render(context, file)   (open, then each page drawn into a bitmap)
        │  DocumentFormat.detect: zip with ppt/presentation.xml → PPTX
        │                         zip with Contents/content.hpf → HWPX
        │                         zip with word/document.xml → DOCX
        │                         OLE2 with a "PowerPoint Document" stream → PPT
        │                         OLE2 with an "HWP Document File" header → HWP
        │                         XML with an <HWPML> root → HWP (laid out here)
        ├── PPTX ── pptx.PptxParser ──┐
        ├── PPT ─── ppt.PptParser ────┼──► slide.Deck ──► slide.SlideRenderer.Pages ──► Canvas
        │                             │                        └── metafile.Metafile ──► draw.Gfx
        ├── HWPX ── hwpx.HwpxParser ──┐
        ├── HWP ─── hwp.HwpParser ────┤
        ├── HWPML ─ hwp.HwpmlParser ──┤   (HWPML and DOCX laid out with hwpx.TextFlow)
        └── DOCX ── docx.DocxParser ──┴──► hwpx.HwpxDoc ──► hwpx.PageDrawer ──► draw.Gfx ──┬──► util.CanvasGfx ──► Canvas
                                                                                        └──► pdf.PdfGfx ──► PdfWriter (browser)

PdfConverter.convert(pdf, output, format)
        pdf.PdfDocument ──► pdf.PdfPageReader ──► convert.PdfLayout ──► convert.ConvPage ──┬──► DocxWriter ──► .docx
          (objects,           (characters,          (lines, tables,       (paragraphs,      ├──► HwpxWriter ──► .hwpx
           encryption,         rulings,             reading order,         tables,          └──► HwpWriter ───► .hwp
           pages)              pictures)            paragraphs)            pictures)

DocumentConverter.convert(document, output, format)
        DOCX / HWPX / HWP ──► hwpx.HwpxDoc ──► convert.DocConversion ──► convert.ConvPage ──► the same writers
                              (laid-out lines,   (lines joined into paragraphs,
                               tables, pictures)  tables cell for cell, pictures)
```

Everything except `OfficeCanvas`, `OfficeDocument`, `PdfConverter`, `DocumentConverter`, `ConvertFormat`, `DocumentFormat` and `OfficeCanvasException` is `internal`.

The module is Kotlin Multiplatform:

| Source set | What | Built for |
|---|---|---|
| `src/commonMain` | the converter (`pdf`, `convert`); every reader (`pptx`, `ppt`, `docx`, `hwp`, `hwpx`) and both models (`slide/SlideModel`, `hwpx/HwpxModel`) with the layout for formats that save none (`TextFlow`, `PageFlow`); the Hangul and Word page drawing (`hwpx/PageDrawer`, `EquationLayout`) onto the `draw.Gfx` interface, and `pdf/PdfGfx`, a `Gfx` that writes a PDF page; `base`, `xml`, `ole`, the EMF and WMF players (`metafile/Metafile`, drawing onto `draw.Gfx`, so metafiles come out the same on a slide, a Hangul or Word page, and in a browser PDF), and the picture byte wrappers (`metafile/TiffDecoder`, `MetaBytes`) | Android and WebAssembly (`wasmJs`, which the `web` module puts in a page) |
| `src/main/java` (androidMain) | the slide renderer (`slide/SlideRenderer`, `metafile/SvgRenderer`), `util/CanvasGfx` (`Gfx` on a `Canvas`, with `AndroidText`), `util/PdfCanvas` (a canvas whose drawing becomes a PDF page), `OfficeCanvas`, text measuring for layout (`hwpx/Measure.android.kt`), and what opens files (`*Parser.parse(file)`, `Ole2Reader.open(file)`, `openZip`, the `File`-based `PdfConverter`) | Android |
| `src/wasmJsMain` | the platform hooks for the browser, `draw/WebText` (the browser's text, glyph outlines traced), and `ByteArray`-based `PdfConverter` and `DocumentConverter` | WebAssembly |

Common code uses only the Kotlin standard library. What the JVM used to give is in `base`: inflate and deflate, CRC-32, MD5, SHA-2, AES, a zip reader (`ZipArchive`), byte buffers and text helpers; `xml` is a DOM parser with the JVM's names (`Element`, `NodeList`, `getAttribute`...), refusing DTDs. What only a platform has is asked of it through `base/Platform.kt` (`expect`/`actual`): temporary storage (a file on Android, memory in the browser), legacy text encodings (Java's charsets, the browser's `TextDecoder`), NFKC, bidirectional levels, JPEG decoding and encoding, drawing vector art, and laying the Word file out to keep each PDF page one page (a file on Android, memory in the browser). The browser draws vector art with an OffscreenCanvas, decodes JPEGs with `base/Jpeg` (baseline and progressive, gray, YCbCr, RGB, CMYK and YCCK, upsampled and converted as libjpeg does) and encodes the CMYK JPEG made RGB again with `base/JpegEncoder` (baseline, 4:2:0, libjpeg's tables): the browser itself decodes and encodes only asynchronously.

All the readers are common code. Laying out Word and HWPML measures text with the platform (`hwpx/Measure.kt`: `spanWidthHu`, `equationExtent`): on Android with the renderer's own faces, so lines break where they are drawn; in the browser with an OffscreenCanvas and the system's faces. The Hangul and Word pages are drawn by common code (`hwpx/PageDrawer`) onto `draw.Gfx`, a small canvas interface (save and restore, translate and scale, rectangle clips, filled and stroked shapes, text in a `TextStyle`, pictures by their bytes); on Android `util.CanvasGfx` draws it on a `Canvas` exactly as the renderer drew before, in the browser `pdf.PdfGfx` writes it into a PDF and `draw.WebCanvasGfx` draws it on an OffscreenCanvas (equations made pictures in conversions). The slide renderer still draws with Android's classes. Besides the hooks above, `Platform.kt` asks for a lock (`locked`, nothing in the browser) and Java's number formats (`formatFixed`, `formatSignificant`, for chart labels).

## Drawing pages

Both renderers are `util.PageSource`s: a parsed document whose pages draw onto any `Canvas`. A page is drawn in *reference pixels*, the page's long side 1600 px (`PageSource.REF_LONG_SIDE_PX`, the default `render` size), whatever size it ends up. Everything the renderers decide in pixels (text measured and broken into lines, a slide's auto-fit shrinking, an HWPX line squeezed into its column, rounding to whole pixels) is decided there, so it comes out the same at every size, and the canvas matrix takes the drawing to its real size: `OfficeDocument.drawPage` scales reference pixels to points under the caller's matrix, and `render` scales them to its bitmap (exactly 1:1 at 1600 px, which keeps those images pixel for pixel what drawing straight into the bitmap gave).

What depends on the device rather than the page is read from the canvas matrix (`util.DeviceScale`): the thinnest a line may be (a device pixel, not a reference pixel that becomes 20 px at 20x), and the size a picture is decoded at. Elements that can't reach the clip are skipped (`quickReject` on generous bounds: turned, with outline, arrowheads and shadow); text boxes always draw, since their text can run past the box, but laid-out text is kept for the page drawn last (`SlideRenderer.Pages.texts`) and `StaticLayout` draws only the lines in the clip. Decoded pictures are kept in a `util.PictureCache` within a byte budget, at each size they were needed, and a lookup returns the decoding `SafeBitmaps` would have made for the size asked.

In the browser, Word and Hangul pages are written as PDFs by `pdf.DocumentPdf`: `PageDrawer` draws each page onto a `pdf.PdfGfx`, which keeps a scale, an offset and a clip and writes paths, strokes and pictures straight to `PdfWriter`. Its text comes from a `pdf.GlyphSource`: in the browser `draw.WebText` measures with an OffscreenCanvas and, since the browser gives no glyph outlines, draws each glyph once at 320 px (where browsers draw text as filled paths with plain coverage at the edges) and `pdf.GlyphTrace` traces it back: the edge where coverage crosses one half, interpolated between pixel centers (marching squares), thinned to within 0.2 px (Douglas-Peucker), so the outline stays within a few thousandths of an em of the font's. Layout measures with the same `WebText`, so lines are broken with the widths they are drawn at. Pictures are decoded in common code (`base/Png`, `base/Bmp` for BMP and GIF, `base/Jpeg`), a JPEG drawn about its own size going in as the file.

On Android a PDF is drawn by the same code onto a `util.PdfCanvas`: a `Canvas` with no bitmap that keeps its own matrix and clip and hands each call to `PdfWriter`. Paths go in as straight pieces within 0.01 pt of the curve (`Path.approximate`), strokes as their outlines (`Paint.getFillPath`, which also applies dashes), and text a character at a time: the glyph's outline at 1000 units an em from the paint's typeface (fallback fonts included), placed at the advance Android measured, a ligature's advance shared among its letters. A paint with a shader or a mask filter is drawn into a picture of just its part of the page. While a PDF is written, `SafeBitmaps.Sources` remembers the JPEG file each picture was decoded from, so one drawn about its own size goes in as that file. `DeviceScale` treats a PDF page's points as `dpi / 72` pixels, so pictures are decoded and hairlines drawn for print.

## Packages

**`slide`**: the model both slide parsers produce, and the renderer that draws it.
- `SlideModel.kt`: `Deck` → `Slide` → `Element` (`Shape`, `Picture`, `Table`). All geometry is in EMU (914400 per inch). Text is `TextBody` → `Paragraph` → `Run`. Parsing resolves every kind of inheritance (theme, layout, master, placeholder), so the renderer never looks anything up.
- `SlideRenderer.kt`: draws a `Deck` onto `android.graphics.Canvas`, one slide at a time (`SlideRenderer.Pages`). Text is laid out with `StaticLayout`, but line height, paragraph spacing and font sizes follow PowerPoint's rules rather than Android's defaults (see FORMAT_NOTES).
- `OfficeFonts.kt`: loads the bundled fonts and maps a document's font name to Carlito (Calibri), Liberation Sans, Serif or Mono.

**`pptx`**: the 2007+ XML format.
- `PptxParser`: presentation → slide list → each slide with its layout, master and theme; placeholders, backgrounds, groups, pictures, tables, SmartArt drawings.
- `Chart.kt` (`ChartParser`): a chart part laid out as ordinary shapes (bars as rectangles, lines and slices as outlines, labels as text boxes), so the renderer needs nothing chart-specific.
- `Theme`: the color scheme, color map, theme fonts and format scheme; color modifiers and fills, including style references.
- `Text`: list styles, paragraph and run properties, body properties, numbering.
- `Geometry`: preset shape formulas and custom geometry paths.
- `Xml`: namespaces and DOM helpers, with external entities disabled.

**`ppt`**: the binary PowerPoint 97–2003 format. Pictures stay in the file: the blip store reads a picture's record when it is drawn, and the deck keeps the file open until `OfficeCanvas` closes it (`Deck.resources`).
- `PptRecords`: record header parsing and navigation.
- `PptParser`: persist directory, slide list, masters, hidden slides; assembles a `Deck`.
- `PptShapes`: the OfficeArt ("Escher") shape tree: groups, anchors, fill, line, pictures, the picture store.
- `PptGeometry`: freeform paths and preset shape outlines.
- `PptText`: text atoms, character and paragraph formatting, master text styles, bullets, automatic numbering, tab rulers, symbol fonts.
- `PptColors`: color schemes and color references.

**`hwpx`**: the model both Hangul formats produce, and its renderer. Elements are data classes, so the parsers keep sets of them by identity with `ElementSet` and `ElementMap`, over a serial number each element gets.
- `HwpxModel.kt`: pages of lines (each a list of styled spans with the line's position, width, baseline and alignment), tables (cells with borders, fill, vertical alignment and their own lines, tables and pictures), pictures (with crop) and drawing objects (outlines with fill, line and text box content; groups as drawings holding drawings), in HWPUNIT (7200 per inch) relative to the body area.
- `HwpxParser`: OWPML (the HWPX XML).
- `PageFlow`: splits a section's positioned elements into pages and continues tables and floating objects on the next page.
- `Equation.kt` (`EquationParser`): Hangul's equation scripts as a tree; `EquationLayout`: that tree typeset onto a `Gfx` with the platform's text, fitted to the box Hangul saved.
- `Numbering.kt`: paragraph numbers and bullets, counted through the document and put in front of a paragraph's first line.
- `PageDecor`: headers, footers and the page number for each page (odd and even, changing where their controls appear), and where an object placed relative to its paragraph goes.
- `PageDrawer` (common): draws a page onto a `Gfx`, placing spans by alignment within the width Hangul saved for the line; `HwpxRenderer` (Android) is the `PageSource` that opens a document and draws its pages through it.

**`hwp`**: `HwpParser` reads the binary Hangul 5.0 format (records in OLE2 streams) into the same model; pictures stay in the file until drawn, as in `.ppt` (`HwpxDoc.resources`). Sections whose lines are all saved at the top of the page though not every paragraph starts one are stand-ins another writer left for Hangul to redo (this library's `HwpWriter` writes them), and are laid out with `TextFlow` too; as are HWPX paragraphs saved without `<hp:linesegarray>` (a section with one at its top level is laid out whole). `HwpmlParser` reads HWPML, the older XML form of `.hwp`; it saves no layout, so it breaks lines itself, measuring spans with `spanWidthHu` (the faces and sizes the pages are drawn with), and pages them through `PageFlow`.

**`hwpx/TextFlow`**: line and page layout for formats that save none (HWPML, DOCX, and HWPX and HWP saved without their lines): text broken into atoms (words, or single Hangul characters where those may break), measured with `spanWidthHu`, filled into lines (tab stops, a word wider than a line broken between characters), stacked at the paragraph's line spacing (Hangul's percent, or Word's multiple of a font's single line), and paged through `PageFlow` with `laidOut` set, so pages break only where `TextFlow` breaks them.

**`docx`**: `DocxParser` reads WordprocessingML: styles (document defaults, table style, paragraph and character style chains), numbering, tab stops, paragraph borders and shading, tables, pictures (read from the package when drawn; the zip stays open in `HwpxDoc.resources`), shapes, text boxes and groups (DrawingML through `mc:AlternateContent`, or VML), page breaks, sections, headers and footers, footnotes and endnotes, and lays it all out with `TextFlow` into the Hangul model. Floating objects are placed after their paragraph, on the page it landed on (`PageFlow.put`), unless text wraps them, when they go among the paragraph's lines. `Omml` turns Office Math into the `EqNode` tree that `EquationLayout` typesets for Hangul's equations.

**`pdf`**: reading PDFs. `PdfDocument` maps the file and reads its cross-reference (tables or streams, rebuilt by scanning when damaged), object streams, decryption (`PdfCrypt`: the standard handler with the empty user password) and the page tree. `PdfLexer` and `PdfObjects` are the object syntax, `PdfFilters` the stream filters, `PdfFont` (with `PdfCMap`, `PdfEncodings`, `StandardWidths` and `TrueTypeTables`) maps a font's codes to text and widths, `PdfPageReader` runs a page's content and annotation appearances into characters, rulings, filled rectangles and pictures, and `PdfImages` turns pictures into PNG or JPEG files. `PdfWriter` goes the other way: it writes a PDF a page at a time from filled paths, clips, pictures (each written once: a JPEG file as it is, or JPEG or deflated with PNG predictors) and text in Type 3 fonts built from the glyph outlines it is handed, with ToUnicode maps.

**`convert`**: rebuilding and writing documents. `PdfLayout` turns a page's content into a `ConvPage` (`ConvModel`: paragraphs of styled runs, tables, pictures, header and footer); `DocxWriter`, `HwpxWriter` and `HwpWriter` write those pages as they come (`PageSink`), with `PlainZip` and `CfbWriter` for the containers. `PdfConverter` makes two light passes first (headers and footers, margins) and then one per page. `DocConversion` does the same for a Word or Hangul document from what the renderer reads: each page's lines (the parsers mark a paragraph's last line, and a line whose trailing spaces Hangul dropped) joined into paragraphs, indents and spacing from where the lines lie, tables cell for cell (the pieces of one a page broke, which `PageFlow` marks, joined again), pictures, shapes and equations drawn as pictures, and what lies above and below the body as the header and footer. A page the text only ran onto goes on without a break, so the word processor breaks pages where its own layout fills them; a page the document broke (room left at the foot of the page before) starts a page.

**`ole`** (common): `Ole2Reader`, the OLE2 / Compound File container shared by `.ppt` and `.hwp` (FAT, mini-FAT, storage tree). It reads streams from its source when asked for rather than loading the file whole (on Android `Ole2Reader.open(file)` maps the file); close it when done.

**`metafile`**: players for the vector picture formats Office uses, which `BitmapFactory` can't decode: `Metafile` (EMF and WMF, played onto any `draw.Gfx`: a `Canvas`, a PDF page, a browser canvas; each `Gfx.picture` hands a metafile to it when the bytes aren't a bitmap), `SvgRenderer` (the SVG subset of Office icons, Android only), plus `TiffDecoder` (TIFF to BMP).

**`xml`** (common): `XmlParser` and the DOM it builds; nesting stops at 10,000 levels.

**`util`**: `SafeXml` (XML parsing for untrusted parts with `xml.XmlParser`: DTDs refused, parts capped at 32 MB; `openZip` opens a document as a `ZipArchive` over a mapping of the file), `SafeBitmaps` (raster decoding with a pixel budget), `PictureCache` (decoded pictures kept between draws), `DeviceScale` (pixel sizes from the canvas matrix), `PageSource` (a document's pages drawn onto any canvas) and `Limits` (pages, nesting, input size).

## Memory

`render` draws a page, hands the bitmap to the caller and moves on. A 60-slide deck at 1600 px would be around 350 MB of bitmaps if they were collected into a list first. Large embedded photos are decoded with `inSampleSize` close to their drawn size on the device. An `OfficeDocument` holds its parsed model, the open file, decoded pictures up to its cache size (48 MB by default, 32 MB while `render` runs) and the text of one page; `close` releases them.

## Adding a feature

1. Find out what the file really stores before writing code: `tools/pptdump.py` for `.ppt` records, `tools/hwpdump.py` for `.hwp` records, `tools/wmfdump.py` for metafile records, or unzip a `.pptx` / `.hwpx`.
2. Put a slide that uses the feature into a generator (`tools/make_pptx_features.py` for `.pptx` features, `tools/make_feature_deck.py` for features of the `.ppt` path) and regenerate the fixtures with `tools/build_fixtures.sh`.
3. Extend the parser so the feature ends up in the model, and the renderer if the model needs a new field.
4. Check the result against LibreOffice with `tools/compare.sh`, and add an assertion to the matching test.
