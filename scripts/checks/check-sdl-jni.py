"""Verify that SDL's native registrations match the launcher's Java bindings."""
import re
import sys
from pathlib import Path

JAVA_ROOT = Path(__file__).resolve().parents[2] / 'android/app/src/main/java/org/libsdl/app'
TYPES = dict(void='V', boolean='Z', byte='B', char='C', short='S', int='I', long='J',
             float='F', double='D', String='Ljava/lang/String;', Object='Ljava/lang/Object;')


def descriptor(name):
    base = name.removesuffix('[]')
    if base != name:
        return '[' + descriptor(base)
    return TYPES[name]


def declarations(class_name):
    java = (JAVA_ROOT / f'{class_name}.java').read_text(encoding='utf-8')
    java = re.sub(r'/\*.*?\*/|//[^\n]*', '', java, flags=re.S)
    methods = set()
    for result, method, params in re.findall(r'\bnative\s+([\w.\[\]]+)\s+(\w+)\s*\(([^)]*)\)\s*;', java):
        args = [p.strip().removeprefix('final ').split()[0] for p in params.split(',') if p.strip()]
        methods.add((method, '(' + ''.join(map(descriptor, args)) + ')' + descriptor(result)))
    return methods


def version(source, pattern):
    result = []
    for part in ('MAJOR', 'MINOR', 'MICRO'):
        match = re.search(pattern.format(part=part), source, re.M)
        if not match:
            raise ValueError(f'Missing SDL {part} version')
        result.append(match[1])
    return '.'.join(result)


def check(sdl):
    header = (sdl / 'include/SDL3/SDL_version.h').read_text(encoding='utf-8')
    java = (JAVA_ROOT / 'SDLActivity.java').read_text(encoding='utf-8')
    native_version = version(header, r'^#define\s+SDL_{part}_VERSION\s+(\d+)')
    java_version = version(java, r'\bSDL_{part}_VERSION\s*=\s*(\d+)')
    if native_version != java_version:
        raise ValueError(f'SDL native/Java version mismatch: {native_version} / {java_version}')
    classes = set()
    count = 0
    for path in ('src/core/android/SDL_android.c', 'src/hidapi/android/hid.cpp'):
        text = (sdl / path).read_text(encoding='utf-8')
        tables = re.findall(r'JNINativeMethod\s+(\w+)_tab\s*\[[^\]]*\]\s*=\s*\{(.*?)\n\s*\};', text, re.S)
        if not tables:
            raise ValueError(f'No JNI registration tables in {path}')
        for name, body in tables:
            entries = re.findall(r'\{\s*"([^"]+)"\s*,\s*"([^"]+)"', body)
            if not entries:
                raise ValueError(f'Empty JNI registration table: {name}')
            missing = set(entries) - declarations(name)
            if missing:
                raise ValueError(f'Missing Java declarations in {name}: {sorted(missing)}')
            classes.add(name)
            count += len(entries)
    required = {'SDLActivity', 'SDLInputConnection', 'SDLAudioManager', 'SDLControllerManager', 'HIDDeviceManager'}
    if required - classes:
        raise ValueError(f'Missing JNI tables: {sorted(required - classes)}')
    print(f'PASS: SDL {native_version} and {count} JNI registrations match across {len(classes)} classes')


if __name__ == '__main__':
    check(Path(sys.argv[1]))
