"""Standalone, offline viewer for photographs from a native biome capture."""
import base64
from html import escape
from io import BytesIO


VIEW_NAMES = {"aerial": "항공 뷰", "side": "사선 뷰", "detail": "근접 뷰", "reference": "지정 시점"}


def paired_views(images):
    sites = {}
    for image in images:
        sites.setdefault(image["siteId"], {})[image["view"]] = image["id"]
    ids = []
    for site, views in sites.items():
        if "aerial" not in views or "side" not in views:
            raise ValueError(f"Missing aerial or oblique photo at {site}")
        ids.extend([views["aerial"], views["side"]])
    return ids


def write_gallery(path, images, labels):
    from PIL import Image

    if not images or len(labels) != len(images):
        raise ValueError("Each photo needs a caption")
    figures = []
    for i, (image, label) in enumerate(zip(images, labels)):
        with Image.open(image["path"]) as original, BytesIO() as encoded:
            original.convert("RGB").save(encoded, "JPEG", quality=93, subsampling=0)
            data = base64.b64encode(encoded.getbuffer()).decode("ascii")
        caption = escape(f'{label} · {VIEW_NAMES[image["view"]]}')
        hidden = " hidden" if i else ""
        figures.append(f'<figure{hidden}><img alt="{caption}" src="data:image/jpeg;base64,{data}">'
                       f'<figcaption>{caption}</figcaption></figure>')
    page = """<!doctype html>
<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>바이옴 사진 검토</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#141716;color:#f3f4ee;font:1rem/1.5 "Malgun Gothic",sans-serif}
main{width:min(100%,1700px);margin:auto;padding:clamp(8px,2vw,24px)}
figure{margin:0}img{width:100%;height:calc(100vh - 145px);height:calc(100dvh - 145px);object-fit:contain;display:block}
figcaption{text-align:center;margin:8px 0;font-weight:600}nav{display:flex;align-items:center;justify-content:center;gap:1rem}
button{font:inherit;border:1px solid #6d7970;border-radius:6px;padding:6px 15px;background:#263329;color:inherit;cursor:pointer}
button:focus-visible{outline:3px solid #b6de9a}button:disabled{opacity:.4;cursor:default}output{font-variant-numeric:tabular-nums}
</style></head><body><main>""" + "".join(figures) + """
<nav aria-label="사진 이동"><button id="prev" type="button" aria-keyshortcuts="ArrowLeft">← 이전</button>
<output aria-live="polite"></output>
<button id="next" type="button" aria-keyshortcuts="ArrowRight">다음 →</button></nav></main>
<script>
const photos = document.querySelectorAll('figure');
const previous = document.querySelector('#prev'), next = document.querySelector('#next');
let index = 0;
function show(position) {
  photos[index].hidden = true;
  index = Math.max(0, Math.min(photos.length - 1, position));
  photos[index].hidden = false;
  previous.disabled = index === 0;
  next.disabled = index === photos.length - 1;
  document.querySelector('output').textContent = (index + 1) + ' / ' + photos.length;
}
previous.onclick = () => show(index - 1);
next.onclick = () => show(index + 1);
document.addEventListener('keydown', event => {
  if (event.altKey || event.ctrlKey || event.metaKey) return;
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault();
    show(index + (event.key === 'ArrowLeft' ? -1 : 1));
  }
});
show(0);
</script></body></html>"""
    path.write_text(page, encoding="utf-8")
