"""Collect literal case declarations without executing suite code during preview."""
import ast
from dataclasses import dataclass
from fnmatch import fnmatchcase
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]
SUITES = Path(__file__).parent / 'suites'


@dataclass(frozen=True)
class Case:
    id: str
    name: str
    tags: tuple[str, ...]
    requires: tuple[str, ...]
    timeout: int
    depends: tuple[str, ...] = ()
    paths: tuple[str, ...] = ()
    source: str = ''
    function: str = ''
    aliases: tuple[str, ...] = ()

    @property
    def group(self):
        return self.id.split('.')[0]


def case(**metadata):
    return lambda fn: fn


def declaration(node, path):
    annotations = [d for d in node.decorator_list if isinstance(d, ast.Call)
                   and isinstance(d.func, ast.Name) and d.func.id == 'case']
    if not annotations and not node.name.startswith('test_'):
        return None
    if len(annotations) != 1 or len(node.decorator_list) != 1 or annotations[0].args:
        raise ValueError('expected a single @case with keyword arguments')
    if isinstance(node, ast.AsyncFunctionDef) or len(node.args.args) != 1 or node.args.kwonlyargs or node.args.posonlyargs:
        raise ValueError('expected a synchronous function taking ctx')
    args = {k.arg: ast.literal_eval(k.value) for k in annotations[0].keywords}
    if len(args) != len(annotations[0].keywords) or not args.keys() <= {
            'id', 'name', 'tags', 'requires', 'timeout', 'depends', 'paths', 'aliases'}:
        raise ValueError('duplicate or unknown field')
    for key in ('tags', 'requires', 'depends', 'paths', 'aliases'):
        values = args.get(key, None if key in ('tags', 'requires') else ())
        if not isinstance(values, (tuple, list)) or not all(isinstance(x, str) and x for x in values):
            raise ValueError(f'invalid {key}')
        args[key] = tuple(values)
    c = Case(**args, source=path.as_posix(), function=node.name)
    for key in (c.id, *c.aliases):
        if not re.fullmatch(r'[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*){2,}', key) or key.split('.')[0] != path.parts[0]:
            raise ValueError(f'invalid ID or group: {key}')
    if type(c.timeout) is not int or c.timeout <= 0 or not isinstance(c.name, str) or not c.name.strip():
        raise ValueError('invalid name or timeout')
    if not c.tags or {'release', 'debug'} <= set(c.requires):
        raise ValueError('missing tags or conflicting requirements')
    if set(c.requires) - {'device', 'chrome', 'debug', 'release'}:
        raise ValueError('unknown requirement')
    if set(c.requires) - {'device'} and 'device' not in c.requires:
        raise ValueError('device dependency missing')
    return c


def discover(root=SUITES):
    catalog = {}
    sources = {}
    for file in sorted(root.rglob('test_*.py')):
        source = file.read_text(encoding='utf-8')
        tree = ast.parse(source, filename=str(file))
        compile(tree, str(file), 'exec')
        names = set()
        for node in tree.body:
            if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                continue
            try:
                if node.name in names:
                    raise ValueError('duplicate function ' + node.name)
                names.add(node.name)
                c = declaration(node, file.relative_to(root))
                if not c:
                    continue
                for key in (c.id, *c.aliases):
                    if key in sources:
                        raise ValueError(f'duplicate {key} from {sources[key]}')
                    sources[key] = c.source
                catalog[c.id] = c
            except (ValueError, TypeError) as error:
                raise ValueError(f'{file}:{node.lineno}: {error}') from error
    if not catalog:
        raise ValueError('empty test catalog')
    ordered = []
    visiting = set()
    done = set()

    def visit(key):
        if key in done:
            return
        if key in visiting or key not in catalog:
            raise ValueError('cyclic or missing case: ' + key)
        visiting.add(key)
        for dep in catalog[key].depends:
            visit(dep)
        visiting.remove(key)
        done.add(key)
        ordered.append(catalog[key])

    for key in sorted(catalog, key=lambda item: bool(catalog[item].requires)):
        visit(key)
    return {c.id: c for c in ordered}


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, timeout=20).decode('utf-8', 'surrogateescape')


def changed(base='HEAD'):
    rev = git('rev-parse', '--verify', '--end-of-options', base + '^{commit}').strip()
    out = git('diff', '--name-only', '--no-renames', '-z', rev, '--')
    out += git('ls-files', '--others', '--exclude-standard', '-z')
    return sorted(set(out.split('\0')) - {''})


DOMAINS = {
    'userscripts/*': ('scripts', 'gm', 'tabs'),
    '*/resources/io/github/chromix/*': ('scripts', 'gm', 'tabs', 'adblock'),
    '*/cpp/*': ('browser', 'adblock', 'tabs', 'scripts', 'gm'),
    '*/core/*': ('browser', 'adblock', 'tabs', 'scripts', 'gm'),
    '*/download/*': ('browser', 'gm', 'scripts'),
    'tools/*gm_*': ('gm', 'scripts', 'tabs'),
    'tools/*adblock*': ('adblock', 'tabs'),
    'tools/*navigation*': ('browser', 'tabs', 'scripts', 'gm', 'adblock'),
    'tools/*cold_start*': ('browser', 'tabs', 'scripts', 'gm', 'adblock'),
    '*/script/*': ('scripts', 'gm', 'tabs', 'adblock'),
    '*/adblock/*': ('adblock', 'tabs'), 'adblock-rust/*': ('adblock', 'tabs'),
    '*/ui/*': ('browser','gm','scripts','adblock'), '*/res/values*/*': ('browser','gm','scripts','adblock'),
    '*/host/*': ('browser', 'tabs', 'scripts', 'gm', 'adblock'),
}


def select(catalog, mode, target=None, paths=None, tag=None):
    normal = [c for c in catalog.values() if not set(c.tags) & {'stress', 'fault', 'boundary', 'release-only', 'comparison', 'stress-control', 'recovery', 'discard', 'opener', 'prerender'}]
    reasons = {}

    def include(c, why):
        if c.id not in reasons:
            reasons[c.id] = []
            for dep in c.depends:
                if c in normal and catalog[dep] not in normal:
                    raise ValueError('normal case depends on opt-in case: ' + dep)
                include(catalog[dep], 'dependency:' + c.id)
        if why not in reasons[c.id]:
            reasons[c.id].append(why)

    if mode == 'case':
        requested = catalog.get(target) or next((c for c in catalog.values() if target in c.aliases), None)
        if requested is None:
            raise ValueError('unknown case')
        include(requested, 'requested')
    elif mode == 'suite':
        for c in normal:
            if c.group == target:
                include(c, 'suite:' + target)
    elif tag:
        for c in catalog.values():
            if tag in c.tags:
                include(c, 'tag:' + tag)
    elif paths is not None:
        for path in paths:
            if path.endswith('.md') or path.startswith('docs/'):
                if 'host.docs.links' in catalog:
                    include(catalog['host.docs.links'], 'docs')
                continue
            groups = {g for mask, values in DOMAINS.items() if fnmatchcase(path, mask) for g in values}
            if path.startswith('tools/fixtures/tab-pressure/'):
                groups.update(('tabs','scripts','adblock'))
            matched = [c for c in normal if c.group in groups or path == 'tools/regression/suites/' + c.source
                       or any(fnmatchcase(path, mask) for mask in c.paths)]
            for c in normal:
                if not matched or c in matched or c.group == 'host':
                    include(c, 'affected:' + c.group if matched else 'unmapped change')
    else:
        for c in normal:
            include(c, 'full')
    if not reasons:
        raise ValueError('empty selection; specify a case, group, or changed baseline')
    return [(c, reasons[c.id]) for c in catalog.values() if c.id in reasons]
