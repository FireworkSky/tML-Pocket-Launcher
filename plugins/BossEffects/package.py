"""Build importable DLL patches against local game, SDK and audited mod assemblies."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile


def integer(key, label, default, minimum, maximum):
    return dict(key=key, label=label, type="integer", default=default, min=minimum, max=maximum)


workers = integer("workers", "Maximum particle workers (1 for serial processing)", 2, 1, 4)
targets = [
    ("Calamity", "CalamityMod", "2.2.4", "Calamity combat effects",
     "Reduce smoke in busy fights and update large batches of distortion particles in parallel.",
     [workers, integer("smokePercent", "Smoke retained during busy fights (%)", 50, 10, 100)]),
    ("Fargo", "FargowiltasSouls", "1.7.3.9", "Fargo's Souls projectile trails",
     "Skip distant Mutant projectile glows and trails in busy fights. Projectiles remain visible.",
     [integer("nearRadius", "Full trail radius (pixels)", 320, 160, 800)]),
    ("Wrath", "NoxusBoss", "1.2.31", "Wrath of the Gods particle vertices",
     "Build vertex batches for large particle systems and upload them on the render thread. Compatible with index caching.",
     [workers]),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("csc", "framework", "game", "sdk", "detour", "calamity", "fargo", "wrath"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent
    for name, mod, version, title, description, settings in targets:
        entry = "PocketBossEffects." + name
        refs = [*args.framework.glob("*.dll"), args.game / "tModLoader.dll", args.game / "FNA.dll",
                args.game / "ReLogic.dll", args.sdk, args.detour, getattr(args, name.lower())]
        sources = [root / (name + ".cs")]
        if name != "Wrath":
            sources.append(root / "CombatLoad.cs")
        with tempfile.TemporaryDirectory() as temp:
            dll = Path(temp) / (name + "BossEffects.dll")
            subprocess.run(["dotnet", str(args.csc), "-nologo", "-target:library", "-optimize+",
                            "-deterministic+", "-out:" + str(dll), *("-r:" + str(r) for r in refs),
                            *map(str, sources)], check=True)
            manifest = dict(format=2, apiVersion=1, id="pocket.bosseffects." + name.lower(),
                            name=title, version="1.0.0", scope="mod", targetMod=mod,
                            description=description, assembly=dll.name,
                            patches=[dict(id="main", entryPoint=entry, targetModVersions=[version],
                                          settings=settings)])
            archive = root / (name + ".tmlpatch")
            with ZipFile(archive, "w", ZIP_DEFLATED) as out:
                out.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2))
                out.write(dll, dll.name)
            print(archive)


if __name__ == "__main__":
    main()
