from pathlib import Path
import json
from PIL import Image

root = Path(__file__).resolve().parents[1]
source = root.parents[1] / 'assets' / 'launcher-p2'
manifest = json.loads((source / 'manifest.json').read_text(encoding='utf-8'))
assert manifest['active_variant'] == 'B1'
image = Image.open(source / manifest['active_assets']['full']).convert('RGBA')
for extension, size in [('png', 512), ('icns', 1024), ('ico', 256)]:
    image.resize((size, size), Image.Resampling.LANCZOS).save(root / 'resources' / ('icon.' + extension))
