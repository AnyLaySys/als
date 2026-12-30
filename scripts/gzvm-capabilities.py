"""Create a versioned capability index from a phone probe, or compare at build time."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile

def inventory(raw):
    def read(key):
        return (raw / (key + '.txt')).read_text().strip()

    def names(key):
        title, body = read(key + '-help').split('\n', 1)
        if not title.startswith(('Supported', 'Available', 'Accelerators', 'List of')):
            raise ValueError(title)
        return [line.split()[0] for line in body.split('\n\n')[0].splitlines()]

    def props(key):
        lines = read(key).splitlines()
        if not ('options:' in lines[0] or lines[0].startswith(('There are no options', 'qemu-img:'))):
            raise ValueError(lines[0])
        return {line.split('=', 1)[0].strip(): line.split('=', 1)[1].strip()
                for line in lines if line.startswith('  ') and '=<' in line}

    data = {k: names(k) for k in 'machine accel cpu audio display chardev blockdev netdev'.split()}
    data['nic'] = read('nic-help').split('Available NIC models')[1].splitlines()[1:]
    data['version'] = read('version-version').splitlines()[0]
    data['compiled'] = (raw / 'gzvm-devices.mak').read_text().splitlines()
    data['trace'] = read('trace-help').splitlines()
    data['virt'] = props('machine-virt,help')
    data['smp'] = props('smp-help')
    data['help'] = {key: read(key) for key in ('help-help', 'device-help', 'img', 'io-help', 'io')}
    # The help text embeds the compiler host's absolute build directory.
    data['help']['help-help'] = re.sub(
        r'(?<=default=)/[^\n)]*/sysroot(?=/(?:etc/qemu-if(?:up|down)|libexec/qemu-bridge-helper)\))',
        '<sysroot>', data['help']['help-help'])
    data['options'] = {}
    for line in read('help-help').splitlines():
        if line.startswith('-'):
            for key in line.replace(' or -help ', '/-help ').split()[0].split('/'):
                data['options'].setdefault(key, []).append(line)
    devices = re.findall(r'^name "([^"]+)"', read('device-help'), re.M)
    for group, keys in [('device', devices), ('object', names('object')), ('format', data['blockdev'])]:
        data[group] = {key: props(group + '/' + key) for key in keys}
    data['img'] = {k: read('img/' + k) for k in re.findall(r'^  ([\w-]+) - ', read('img'), re.M)}
    data['io'] = {line.split()[0]: read('io/' + line.split()[0])
                  for line in read('io').splitlines() if ' -- ' in line}
    data['diskTests'] = {}
    for k in 'bochs cloop dmg parallels qcow qcow2 qed raw vdi vhdx vmdk vpc'.split():
        log = read('format/test-' + k)
        if 'does not support image creation' in log:
            data['diskTests'][k] = 'create unsupported'
        elif all(token in log for token in ('file format: ' + k, 'wrote 65536/65536',
                                             'read 65536/65536', 'Images are identical.')):
            data['diskTests'][k] = 'create/write/flush/convert/read/compare'
        else:
            raise ValueError(log)
    return data

def compare(old, new):
    for key in sorted(old.keys() | new.keys()):
        if old.get(key) == new.get(key):
            continue
        a, b = old.get(key), new.get(key)
        if isinstance(a, dict) and isinstance(b, dict):
            for name in sorted(a.keys() | b.keys()):
                if a.get(name) != b.get(name):
                    print(key, name, a.get(name), '=>', b.get(name))
        elif isinstance(a, list) and isinstance(b, list):
            print(key, 'removed', sorted(set(a)-set(b)), 'added', sorted(set(b)-set(a)))
        else:
            print(key, a, '=>', b)

def main():
    p = argparse.ArgumentParser()
    p.add_argument('bundle', type=Path)
    p.add_argument('--raw', type=Path)
    p.add_argument('--baseline', type=Path, default=Path('docs/gzvm-capabilities.json'))
    p.add_argument('--output', type=Path)
    args = p.parse_args()
    with tarfile.open(args.bundle) as archive:
        hashes = {m.name: hashlib.sha256(archive.extractfile(m).read()).hexdigest()
                  for m in archive if m.isfile() and m.name.startswith(('qemu-gzvm/', 'jniLibs/'))}
    old = json.loads(args.baseline.read_text()) if args.baseline.exists() else {}
    if not args.raw:
        if not old or hashes != old['hashes']:
            compare({'hashes': old.get('hashes', {})}, {'hashes': hashes})
            print('ALS: unverified bundle. Run probe-gzvm.sh and compare with --raw before publishing.')
        else:
            print('ALS: runtime and JNI match the probed bundle')
        return
    observed = dict(reversed(line.split(None, 1)) for line in (args.raw / 'runtime.sha256').read_text().splitlines())
    expected = {k[10:]: v for k, v in hashes.items() if k.startswith(('qemu-gzvm/lib/', 'qemu-gzvm/qemu-'))}
    if observed != expected or len(expected) < 3:
        raise ValueError('Phone probe does not match bundle runtime')
    data = dict(inventory(args.raw), hashes=hashes)
    if old:
        compare(old, data)
    for k, v in data.items():
        print(k, len(v) if not isinstance(v, str) else v,
              sum(map(len, v.values())) if k in ('device', 'object', 'format') else '')
    if args.output:
        args.output.write_text(json.dumps(data, indent=2, sort_keys=True) + '\n')

if __name__ == '__main__':
    main()
