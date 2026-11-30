// Converts in a worker, so the page stays responsive. In: {id, bytes, format}. Out: {id, doc, ms} or {id, error}
// (convertDocument returns the reason as a string when it can't convert: a PDF, .docx, .hwpx or .hwp goes in).
// The handler is set before the module loads (loading it awaits the wasm), so no message is missed.
const ready = import('./officecanvas.mjs');
self.onmessage = async (e) => {
  const { id, bytes, format } = e.data;
  try {
    const { convertDocument } = await ready;
    const t = performance.now();
    const doc = convertDocument(new Uint8Array(bytes), format);
    if (typeof doc === 'string') { self.postMessage({ id, error: doc }); return; }
    self.postMessage({ id, doc, ms: Math.round(performance.now() - t) }, [doc.buffer]);
  } catch (err) {
    self.postMessage({ id, error: String(err && err.message || err) });
  }
};
