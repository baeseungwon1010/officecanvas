# OfficeCanvas

Office and Hangul documents on Android, and PDFs back into editable documents, in plain Kotlin with no native code, no server and no dependencies beyond the platform.

- **Render** PowerPoint (`.pptx`, `.ppt`), Word (`.docx`) and Hangul (`.hwpx`, `.hwp`) documents to Android `Bitmap`s, draw any part of a page at any zoom, or write them as PDFs with text that can be searched and copied.
- **Convert** PDFs into Word (`.docx`) and Hangul (`.hwpx`, `.hwp`) documents with paragraphs, tables, pictures, headers and footers rebuilt, and Word and Hangul documents into one another.
- **In the browser**: the converters, and Word and Hangul documents to PDF, also run as WebAssembly. Try it at [baeseungwon1010.github.io/officecanvas](https://baeseungwon1010.github.io/officecanvas/); files never leave the browser.

![Slides rendered by OfficeCanvas next to LibreOffice's rendering of the same .ppt](docs/images/ppt_vs_libreoffice.png)

Showing an Office document in an Android app usually means uploading it to a conversion service, shipping a large native office suite, or paying for a commercial SDK; Apache POI draws through `java.awt`, which Android lacks. Slides and Hangul documents make a small renderer possible because they store where everything goes: PowerPoint saves each shape's position, Hangul each line's and each page break. Word saves no layout, so `.docx` is laid out here by a small layout engine of its own.

## Installation

Releases are built by [JitPack](https://jitpack.io/#baeseungwon1010/officecanvas). In `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

and in your module:

```kotlin
dependencies {
    implementation("com.github.baeseungwon1010:officecanvas:0.6.0")
}
```

A commit hash or `main-SNAPSHOT` works as the version too. To build it yourself, run `./gradlew :officecanvas:publishToMavenLocal` and depend on `io.github.baeseungwon1010:officecanvas:0.6.0` from `mavenLocal()`.

Requirements: minSdk 24, Java 17. The AAR is about 3 MB, most of it the bundled fonts.

## Usage

### Rendering pages

```kotlin
val pageCount = OfficeCanvas.render(context, file) { index, bitmap ->
    File(outDir, "page$index.png").outputStream().use {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    bitmap.recycle()
}
```

- The format is detected from the file's contents (`DocumentFormat.detect(file)`), not its extension.
- Pages are handed over one at a time and never held together, so long decks don't run out of memory. The callback owns each bitmap.
- `longSidePx` (default 1600) sets the size of a page's longer side; the other side follows the page's aspect ratio.
- Rendering is synchronous. Call it off the main thread.
- Anything that isn't a readable PPTX, PPT, DOCX, HWPX or HWP raises `OfficeCanvasException`. Password-protected and distribution-only (배포용) `.hwp` files are encrypted and not supported.
- At most `OfficeCanvas.MAX_PAGES` (1000) pages are rendered.

### Drawing a page at any size

`render` makes whole pages at one size. To show a page sharp at any zoom, open the document once and draw just the part on screen whenever the view settles:

```kotlin
val doc = OfficeCanvas.open(context, file)          // parsed and laid out once; Closeable
doc.pageCount
doc.pageWidthPt(i); doc.pageHeightPt(i)              // page size in points (1/72 in)

val bitmap = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888)
val canvas = Canvas(bitmap)
canvas.translate(-left, -top)                        // the visible part, in pixels at this zoom
canvas.scale(pxPerPt, pxPerPt)                       // page points to pixels
doc.drawPage(i, canvas)                              // only what reaches the clip is drawn

doc.close()
```

- `drawPage` honours whatever matrix and clip the canvas has, and paints the page's area (white, or the slide's background) before drawing it.
- Text is laid out at one fixed size whatever the drawing size, so lines break, justify and shrink to fit as in `render`'s images, and a region drawn at 6x lines up with the same region of the whole page. Hairlines stay about a device pixel thick at any zoom.
- Pictures are decoded at the resolution they land at, and kept between draws in a cache of `pictureCacheBytes` (default 48 MB); the text laid out for the page drawn last is kept too, so drawing the same page again while zooming is quick.
- Use a document from one thread at a time, off the main thread, and draw onto a bitmap-backed canvas. `close()` releases the file and the cached pictures.
- `render` is built on the same drawing: a page drawn with `drawPage` at the size `render` gives comes out the same.

### Writing PDFs

```kotlin
OfficeCanvas.toPdf(context, File(dir, "report.hwp"), File(dir, "report.pdf"))   // or doc.writePdf(outputStream)
```

A page of the PDF for each page or slide, each the size it is in the document, drawn by the same code that draws the bitmaps:

- Text stays text: each character is set in the outline of the font that draws it on the device (fallback fonts included) with its character beside it, so it can be searched and copied and looks the same in any viewer without the font files.
- Lines and shapes stay vectors. A JPEG drawn about its own size goes in as the file itself; other pictures at up to `dpi` (default 200) dots per inch, as JPEG when they look like photographs and losslessly otherwise, and a picture on many pages once.
- What PDF has no plain way to say, gradients and soft shadows, goes in as a picture of just that part.
- Needs Android 8.0 (API 26). It runs on the calling thread and holds one page at a time.

### Converting PDFs

```kotlin
PdfConverter.convert(pdf, File(outDir, "document.docx"), ConvertFormat.DOCX)   // or HWPX, HWP
```

A PDF records where each glyph is drawn, not paragraphs or tables, so the converter reads the drawing and rebuilds the document from it, page by page:

- Text through each font's encoding (ToUnicode maps, the standard encodings and glyph names, CJK CMaps, the embedded font's own tables), with its font, size, weight, slant and color.
- Lines into paragraphs, in reading order, with their alignment, indents, tab stops, line pitch and spacing, and shading behind them. Columns, and text beside a picture, stay side by side, each in a cell of a borderless table.
- Tables from the PDF's rulings, with merged cells, borders and cell shading, including tables ruled only across.
- Pictures (pictures under the text stay behind it), and the header and footer from lines repeated at the top and bottom of the pages, with a page number field.
- Each PDF page starts a new page, and the page size and margins come from the PDF.
- Encrypted PDFs that only restrict printing or copying open as viewers open them. A PDF that needs a password to open raises `OfficeCanvasException`.

What it doesn't rebuild:

- Scanned pages with no text layer come out as their pictures.
- Vector drawings and charts come out as pictures where they were, not as shapes (left out on a plain JVM, which has nothing to draw them with).
- Equations come out as plain text.
- Text boxes join the flow, and text flowing from one column into the next is cut at each column's end.
- The fonts are named but not embedded (metric clones and TeX fonts are named as the common fonts they stand for).

Conversion runs on the calling thread and holds one page at a time. The `.hwpx` and `.hwp` files have been checked with LibreOffice's H2Orestart filter, with pyhwp, and with this library's own readers, but not yet with Hancom's Hangul. They save no line positions (Hangul lays the text out on opening), so OfficeCanvas lays them out too when it draws them.

### Converting Word and Hangul documents

```kotlin
DocumentConverter.convert(File(dir, "report.hwp"), File(outDir, "report.docx"), ConvertFormat.DOCX)   // any of .docx, .hwpx, .hwp (or a PDF) in; DOCX, HWPX or HWP out
```

The document is read as the renderer reads it and put back together: paragraphs with their alignment, indents, tab stops, spacing, fonts, sizes, weights and colors; tables cell for cell with merged cells, borders and shading (one that ran over pages is one table again); pictures, cropped as shown (Windows metafiles go over as themselves, still vectors); shapes and equations as pictures where they sit; the header and footer with the page number as a field (kept off a title page without them, numbering that starts over starting over). Where the text only ran onto the next page it goes on without a break; where the document broke the page, the page breaks. Not carried over as such: styles, list numbering (its labels stay as text), footnotes (their text stays at the page's foot), a text box's place (its text joins the flow), and fields other than the page number.

On 69 real Hangul documents converted to Word, 99.8 % of the text comes out in order, 98.1 % of paragraphs whole and 97.8 % of tables matched; on 81 real Word documents converted to HWPX, 99.7 %, 99.0 % and 98.3 % (scored against the source documents themselves). A page takes 15 to 40 ms on a desktop JVM. [docs/TESTING.md](docs/TESTING.md) has the page counts.

### In the browser

The converter is common Kotlin code built for WebAssembly as well. `./gradlew :web:site` builds the page in `web/build/site` (the page, a worker and the module, about 270 KB compressed); it needs a browser with WebAssembly GC (Chrome and Edge 119, Firefox 120, Safari 18.2). Pages are kept to one page there too, with the Word layout measuring text with the browser's own fonts: on 40 real PDFs (607 pages) every converted file has the PDF's page count, against 35 without it. Vector drawings are drawn with the browser's OffscreenCanvas, and JPEGs that must be decoded (CMYK, or with a soft mask) with the library's own decoder. Word and Hangul documents convert into one another there too.

Word and Hangul documents become PDFs in the browser as well (`DocumentConverter.toPdf`, the page's "PDF" button), drawn by the same page drawing code as on Android. Text is set in the browser's own fonts and stays searchable text: the browser gives no glyph outlines, so each glyph is drawn large once and its outline traced back from the drawing, within a few thousandths of an em of the font's own. Lines, shapes and equations are vectors; PNG, JPEG, BMP and GIF pictures are decoded by the library, and Windows metafiles (EMF, WMF) are played into vectors. Slides are drawn on Android only.

### Files from other people

Documents are parsed as if they could be hostile, since they usually come from someone else:

- XML is read by the library's own parser, the same on every platform, and parts that carry a DTD are refused, so there is no entity expansion and no external entity.
- Sizes and counts read from a file are checked against the data actually present before anything is allocated, every chain or loop in a file is followed at most once, nesting stops at 32 levels, decoded pictures are subsampled to at most 16 million pixels, and output stops at 1000 pages.
- Work that grows with what a file repeats is bounded: content run per PDF page, streams and pictures decoded once a page however often they are drawn, tables of at most 10,000 cells, dashed lines of at most 20,000 dashes.
- PDF JPEG data is copied into a converted document only when it is a JPEG, and only up to its end; converted documents are written out page by page rather than held in memory.
- A damaged shape, picture or slide is skipped; anything worse, including running out of memory, comes out as `OfficeCanvasException` rather than an `Error`.

`MaliciousInputTest`, `PdfMaliciousInputTest` and `PdfLimitsTest` hold the crafted files these rules were written against.

## What is rendered

### Slides

| | PPTX | PPT (97–2003) |
|---|---|---|
| Text with size, color, bold/italic/underline | ✓ | ✓ |
| Inheritance from layout / master / theme | ✓ (position, fill, text styles, body properties, color map) | ✓ (title master → master) |
| Theme colors with modifiers (lumMod, tint, shade, …) | ✓ | — (stored as RGB) |
| Shape styles (`<p:style>` fill, line and font references) | ✓ | — |
| Bullets | ✓ | ✓ incl. symbol-font bullets |
| Automatic numbering (1. a. i. …) | ✓ | ✓ |
| Superscript / subscript | ✓ | ✓ |
| Text highlight | ✓ | — |
| Shrink text on overflow | the scale PowerPoint saved | estimated in PowerPoint's own steps |
| Shape fill and outline | ✓ | ✓ |
| Lines, connectors, arrowheads, flipped shapes | ✓ (straight, elbow, curved) | ✓ |
| Shape outlines | ~65 presets + freeforms | freeforms + common presets |
| Gradient fills | linear, radial, rectangular | linear, axial, radial, rectangular |
| Outer shadows | ✓ (shapes, pictures and text, incl. theme effect styles) | — |
| Groups turned and flipped, group fill | ✓ | as the shapes PowerPoint stores |
| 3-D rotation and extrusion | approximated: the shape drawn into its turned plane, the extrusion swept behind it | — |
| Tables | ✓ incl. table styles; rows grow to fit their text | as the shapes PowerPoint stores |
| SmartArt | from the drawing PowerPoint saves with it | — |
| Charts | bar and column (clustered, stacked, 100%), line, area, pie, doughnut, from the values cached in the chart part; title, legend, axis and value labels | — |
| Pictures | PNG, JPEG, EMF, WMF, SVG; crop | PNG, JPEG, EMF, WMF, DIB, TIFF, PICT with embedded JPEG/PNG; crop |
| Slide background | solid, gradient, picture | solid, picture, gradient |
| Hidden slides | skipped | skipped, as PowerPoint's own export does |

Not rendered: scatter, radar and 3-D charts, inner shadows, glow, reflections, bevels and 3-D lighting, animations, video, embedded OLE objects other than their preview picture.

### Hangul documents

| | HWPX | HWP 5.0 |
|---|---|---|
| Lines and page breaks where Hangul saved them | ✓ | ✓ |
| Files other programs saved without lines (this library's converter among them), laid out here | ✓ | ✓ |
| Character styles, several per line (size, color, bold, italic, underline, 장평, 자간, super/subscript) | ✓ | ✓ (and strikethrough) |
| Paragraph alignment (left, right, center, justify, distribute) and tabs | ✓ | ✓ |
| Paragraph numbers, outline numbers and bullets | ✓ | ✓ |
| Fonts | serif or sans-serif chosen from the face name; Latin text in the bundled metric-compatible fonts | same |
| Tables: cell borders, fills, vertical alignment, nested tables | ✓ | ✓ (gradient fills as their average color) |
| Tables continued across pages, rows taller than a page cut between their lines | ✓ | ✓ |
| Equations (Hangul's equation scripts, typeset again into their saved box) | ✓ | ✓ |
| Objects set like characters in a line of text | ✓ | ✓ |
| Pictures (PNG, JPEG, BMP, GIF; EMF and WMF drawn as vectors) | inline and floating; crop | same |
| Headers and footers (odd/even pages, changing mid-section), page numbers and the page number field, pages hiding them, numbering starting over | ✓ | ✓ |
| Drawing objects: lines, rectangles, ellipses, polygons, groups, text boxes | ✓ (arcs and curves through their points) | ✓ |
| Footnotes, charts, multiple columns | — | — |

Some systems still save `.hwp` files in HWPML, Hangul's older XML format. It saves no line positions, so OfficeCanvas lays it out itself: lines broken to the column width with the same faces it draws with, the paragraph's line spacing, alignment and margins, tables (rows as tall as their cells declare or their text needs), tables placed by offsets, and page breaks. Pictures, headers and footers in HWPML are not drawn yet, and its line breaks can differ from Hangul's where the fonts differ.

### Word documents

Word saves no line breaks or page breaks, so a `.docx` is laid out here: lines broken to the column width with the faces the renderer draws with, set at the paragraph's line spacing, and paged with the section's page size and margins. What is laid out and drawn:

| | DOCX |
|---|---|
| Styles: document defaults, table style, paragraph and character style chains, direct formatting; theme fonts | ✓ |
| Character formatting: size, color, bold, italic, underline, strikethrough, super/subscript, caps, hidden text, shading and highlighter | ✓ |
| Paragraphs: alignment, indents (first line, hanging), spacing before and after (dropped at the top of a page the text ran onto, and between paragraphs of one style when they say so), line spacing (multiple, exact, at least) | ✓ |
| Tab stops (left, center, right) and the default stops | ✓ |
| List numbering in Word's formats (decimal, letters, roman, 가나다, ㄱㄴㄷ, ①, 일이삼, bullets) | ✓ |
| Paragraph borders (one box for a run of paragraphs with the same ones) and shading | ✓ |
| Tables: grid, merged cells, borders from the table style and the cells, shading, cell margins, row heights (an exact one cuts off what doesn't fit); header rows repeat and rows break across pages | ✓ |
| Pictures, inline and floating (placed from the page, the margins or their paragraph; text they wrap goes on below them) | ✓ |
| Shapes (rectangles, rounded rectangles, ellipses, lines) with their fill and outline, text boxes, groups; older VML text boxes and pictures | ✓ |
| Equations, typeset from their structure (fractions, scripts, roots, sums and integrals, delimiters, matrices, accents, functions, limits) | ✓ |
| Footnotes at the bottom of their page, endnotes after the text | ✓ |
| Page breaks, keep-with-next, sections with their own page size and orientation, page borders | ✓ |
| Headers and footers: default, first page and even pages, kept from the previous section; PAGE (with its restart and format) and NUMPAGES fields | ✓ |
| Text wrapping beside a floating object, columns, charts, rotated shapes | — |

## Fonts

Office documents are mostly set in Calibri, Arial, Times New Roman and Courier New, and line breaks depend on their exact glyph widths. The library bundles fonts with the same metrics under `assets/officecanvas/fonts` (SIL Open Font License 1.1): Carlito for Calibri (regular and bold; italics are slanted) and Liberation Sans, Serif and Mono for the other three. Text in scripts these fonts don't cover, such as Hangul, falls back to the device's system fonts, so its line breaks can differ slightly from the original.

## How close is it

Every check compares against LibreOffice, a reference rather than ground truth: where PowerPoint and LibreOffice disagree (symbol fonts, automatic numbering), the renderer follows PowerPoint. The difference score is the mean per-page score from `tools/compare_render.py` (lower is closer).

| What | Documents | Result |
|---|---|---|
| `.pptx` rendering | 34 real decks, 447 slides | difference score 1.8 (6.1 on the first 15 before table styles, theme references, inherited backgrounds, SVG icons and Carlito) |
| `.ppt` rendering | a 75-slide lecture deck | every text baseline within 6 pt on 64 slides; most others are text shrunk to fit, which follows PowerPoint's steps |
| `.hwp`, `.hwpx` rendering | 18 + 11 real documents, about 170 pages | not scored: the reference lays the text out again instead of using Hangul's saved lines, so it is used to find missing features |
| `.docx` layout | 80 real documents, 1,733 pages | page count equal in 45, within 10 % in 71 |
| `.docx` layout | 65 Hangul documents exported to Word (text boxes, floating pictures, equations) | page count equal in 31, within 10 % in 59 |
| PDF → `.docx` | 80 PDFs exported from real Word documents, 1,733 pages | page count equal in all 80, difference score 1.9 |
| PDF → `.docx` | 241 real PDFs of every kind, 4,026 pages | page count equal in 227, within 10 % in 234, difference score 4.05 |
| PDF → `.docx` | 105 PDFs never used while tuning, 1,464 pages | page count equal in 93, difference score 3.0 |

For PDF conversion the converted file is laid out again by LibreOffice and compared with the PDF's own pages. The text read matches PyMuPDF's in 99.5 % of characters, and all 241 PDFs convert, in 230 seconds together on a desktop JVM. Most of what's left is Hangul in fonts the reference lacks, math set in glyphs with no characters behind them, gradients, and 3-D perspective in slides.

None of these documents are in the repository, for copyright and privacy reasons. `tools/compare.sh` runs the same comparison on any document; see [docs/TESTING.md](docs/TESTING.md).

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): packages, data flow, common and platform code, and where to add a format feature
- [docs/FORMAT_NOTES.md](docs/FORMAT_NOTES.md): what the files actually contain, and the traps found while reading them
- [docs/TESTING.md](docs/TESTING.md): test documents, hostile input, and the comparison tools

The `sample` module is a one-screen app: pick a document and its pages appear in a list.

## 한국어 소개

OfficeCanvas는 PPTX·PPT·DOCX·HWPX·HWP 문서를 안드로이드 기기 안에서 이미지로 그리고, PDF를 고쳐 쓸 수 있는 DOCX·HWPX·HWP 문서로 바꾸는 Kotlin 라이브러리입니다. 서버나 네이티브 라이브러리 없이 동작합니다.

- **문서 그리기**: 슬라이드와 한글 문서는 도형과 줄의 최종 위치가 파일에 저장되어 있어 그 위치를 그대로 읽어 그립니다(HWPX `<hp:lineseg>`, HWP `PARA_LINE_SEG`). 줄 위치를 저장하지 않는 Word 문서, 옛 XML 형식(HWPML) `.hwp`, 다른 프로그램이 줄 위치 없이 저장한 HWPX·HWP(이 라이브러리의 변환 결과 포함)는 직접 줄과 쪽을 나눕니다. `OfficeCanvas.render`로 페이지를 차례로 받거나, `OfficeCanvas.open`으로 한 번 열어 두고 `drawPage`로 화면에 보이는 부분만 원하는 배율로 그립니다.
- **PDF로 저장**: `OfficeCanvas.toPdf`가 문서를 같은 그리기 코드로 PDF에 씁니다. 글자는 검색·복사되는 글자로, 선과 도형은 벡터로, 그림은 200dpi까지 들어갑니다(Android 8.0 이상).
- **PDF 변환**: `PdfConverter.convert`가 글자를 글꼴의 인코딩으로 읽고 줄·문단·표(병합된 칸과 테두리 포함)·그림·머리말과 꼬리말을 다시 짜서 DOCX·HWPX·HWP로 씁니다.
- **Word ↔ 한글 변환**: `DocumentConverter.convert`가 DOCX·HWPX·HWP를 서로 바꿉니다. 문단 모양, 표, 그림, 도형과 수식(그림으로), 머리말·꼬리말과 쪽 번호를 옮기고, 저절로 넘어간 쪽은 이어 쓰고 문서가 나눈 쪽은 나눕니다.
- **웹**: 같은 변환기와 Word·한글 문서의 PDF 저장이 브라우저에서도 돕니다. [baeseungwon1010.github.io/officecanvas](https://baeseungwon1010.github.io/officecanvas/)에서 써 볼 수 있고, 파일은 브라우저 밖으로 나가지 않습니다. PDF의 글자는 브라우저의 글꼴로 쓰고, 검색·복사되는 글자로 들어갑니다.
- **설치**: JitPack 저장소를 추가하고 `com.github.baeseungwon1010:officecanvas:0.6.0`을 의존성으로 넣습니다. 암호가 걸린 문서와 배포용 문서는 열 수 없습니다.
- **라이선스**: CC BY-ND 4.0. 상업적 용도를 포함해 누구나 무료로 쓸 수 있고(출처 표시), 수정하거나 옮긴 판을 배포하려면 작성자의 허락이 필요합니다. 수정하지 않은 라이브러리를 앱에 넣어 쓰는 것은 2차 저작물이 아닙니다.

## License

[CC BY-ND 4.0](LICENSE): free for anyone to use, copy and share, commercially too, with credit to "OfficeCanvas by Bae Seungwon". Modified versions, translations and ports may not be shared without the author's permission (ask in an issue). Using the library unmodified in your own software, under whatever license your software has, is not a modification; [NOTICE](NOTICE) spells this out. Versions up to 0.6.0 were released under Apache 2.0 and stay under it. The bundled Liberation and Carlito fonts are under the SIL Open Font License 1.1.
