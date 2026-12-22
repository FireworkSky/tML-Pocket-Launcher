"""Create the red tModLoader tree icon used only by the Infer TML package."""

from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "android/app/src/main/res/drawable-nodpi"


def run(*args: str) -> None:
    subprocess.run(["magick", *args], check=True)


def recolor_tree(source: Path, destination: Path, mask_expression: str) -> None:
    with tempfile.TemporaryDirectory(prefix="infer-icon-") as temporary:
        temp = Path(temporary)
        red = temp / "red-hue.png"
        mask = temp / "tree-mask.png"
        alpha = temp / "source-alpha.png"
        mask_alpha = temp / "tree-mask-alpha.png"
        red_layer = temp / "red-layer.png"

        # Shift only hue to crimson, retaining each leaf pixel's brightness and shade.
        run(
            str(source), "-colorspace", "HSL", "-channel", "R", "-evaluate", "set", "99%",
            "+channel", "-colorspace", "sRGB", str(red),
        )
        run(str(source), "-alpha", "off", "-fx", mask_expression, str(mask))
        run(str(source), "-alpha", "extract", str(alpha))
        run(str(mask), str(alpha), "-compose", "Multiply", "-composite", str(mask_alpha))
        run(str(red), str(mask_alpha), "-compose", "CopyOpacity", "-composite", str(red_layer))
        destination.parent.mkdir(parents=True, exist_ok=True)
        run(str(source), str(red_layer), "-compose", "Over", "-composite", str(destination))


def main() -> None:
    # The tModLoader gear icon uses green foliage. Leave the gear, trunk, and
    # background untouched while shifting the tree canopy to crimson.
    green_leaves = "((g-r)>0.04 && (g-b)>0.03 && g>0.15) ? 1 : 0"
    recolor_tree(
        RES / "launcher_tmodloader.webp",
        RES / "launcher_tmodloader_infer.png",
        green_leaves,
    )
    print("Created the Infer TML red tModLoader tree icon.")


if __name__ == "__main__":
    main()
