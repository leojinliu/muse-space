"""Compile focused production Kotlin sources from the existing offline compiler cache."""
import os
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / 'tools/gradle-cache')) / 'caches/modules-2/files-2.1'
VERSION = re.search(r'kotlin = "([^"]+)"', (ROOT / 'gradle/libs.versions.toml').read_text())[1]

def jar(group, name, version='*'):
    return str(sorted((CACHE / group / name).glob(f'{version}/*/{name}-*.jar'))[-1])

STDLIB = jar('org.jetbrains.kotlin', 'kotlin-stdlib', VERSION)
ANNOTATIONS = jar('org.jetbrains', 'annotations')
COMPILER = os.pathsep.join([jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', VERSION), STDLIB,
    ANNOTATIONS, jar('org.jetbrains.kotlin', 'kotlin-reflect'),
    jar('org.jetbrains.kotlin', 'kotlin-script-runtime', VERSION), jar('org.jetbrains.intellij.deps', 'trove4j')])

def compile_kotlin(sources, output, classpath=()):
    subprocess.run(['java', '-XX:ActiveProcessorCount=2', '-Xmx1024m', '-cp', COMPILER,
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
        '-classpath', os.pathsep.join([STDLIB, ANNOTATIONS, *map(str, classpath)]),
        '-d', str(output), *map(str, sources)], check=True, timeout=180)
