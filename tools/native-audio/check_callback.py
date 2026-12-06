"""Exercise the actual bundled native callbacks, without compiling outside Gradle."""
import ctypes as c
import json
import pathlib
import os
import sys
import time

sys.stdout.reconfigure(encoding='utf-8')

root = pathlib.Path(__file__).resolve().parents[2]
library_path = os.environ.get('DANGO_AUDIO_CHECK_DLL') or str(
    root / 'src/main/resources/assets/fmusicdango/native/windows-x86_64/dango_audio.dll')
lib = c.CDLL(library_path)
lib.da_error.restype = c.c_char_p
lib.da_devices.argtypes = [c.c_int]
lib.da_devices.restype = c.c_char_p
lib.da_open.argtypes = [c.c_int, c.c_char_p, c.c_int, c.c_int, c.c_int]
lib.da_open.restype = c.c_uint64
lib.da_write.argtypes = [c.c_uint64, c.c_void_p, c.c_int]
lib.da_control.argtypes = [c.c_uint64, c.c_int, c.c_float]
lib.da_stats.argtypes = [c.c_uint64, c.POINTER(c.c_int64)]
lib.da_close.argtypes = [c.c_uint64]

def check(ok):
    if not ok:
        raise RuntimeError(lib.da_error().decode('utf-8', errors='replace'))

def status(h):
    values = (c.c_int64 * 9)()
    check(lib.da_stats(h, values) == 0)
    return dict(zip(('position_us', 'buffered_frames', 'underruns', 'device_xruns',
                     'callbacks', 'latency_frames', 'callback_frames', 'lost', 'starts'), values))

def control(h, command, value=0):
    check(lib.da_control(h, command, value) == 0)

def write(h, frames):
    pcm = (c.c_int16 * (frames * 2))()
    sent = 0
    deadline = time.monotonic() + 10
    while sent < frames * 4:
        count = lib.da_write(h, c.byref(pcm, sent), frames * 4 - sent)
        check(count >= 0)
        sent += count
        if count == 0:
            assert time.monotonic() < deadline, 'Native producer stalled'
            time.sleep(.001)

results = []
rate = int(os.environ.get('DANGO_AUDIO_CHECK_RATE', '48000'))
for mode in map(int, sys.argv[1:] or (3, 4, 5)):
    backend = {3: 'DirectSound', 4: 'WASAPI', 5: 'ASIO'}[mode]
    print('Probing', backend, flush=True)
    names = lib.da_devices(mode)
    check(names is not None)
    names = names.decode('utf-8').splitlines()
    print(backend, names, flush=True)
    if not names:
        results.append(dict(backend=backend, skipped='No installed output drivers'))
        continue
    h = lib.da_open(mode, b'', rate, 2, 1000)
    if not h and mode == 5:
        results.append(dict(backend=backend, status='UNAVAILABLE', device_count=len(names),
                            error=lib.da_error().decode('utf-8', errors='replace')))
        print(json.dumps(results[-1]), flush=True)
        continue
    check(h != 0)
    try:
        control(h, 4, 0)
        write(h, rate * 3 // 4)
        control(h, 1)
        before = status(h)
        # No producer calls for 350 ms: the callback must keep playing the native ring.
        time.sleep(.350)
        after = status(h)
        assert after['callbacks'] > before['callbacks'] and after['position_us'] > before['position_us'] + 200000, (before, after)
        assert after['underruns'] == 0, after
        control(h, 2)
        paused = status(h)['position_us']
        time.sleep(.080)
        assert status(h)['position_us'] == paused
        control(h, 1)
        for _ in range(60):
            write(h, rate // 20)
        control(h, 5)
        deadline = time.monotonic() + 5
        while status(h)['buffered_frames']:
            assert time.monotonic() < deadline
            time.sleep(.002)
        final = status(h)
        assert final['position_us'] == 3750000 and final['underruns'] == 0, final
        control(h, 3)
        tail = rate // 1000
        write(h, tail)
        control(h, 5)
        time.sleep(.150)
        assert status(h)['position_us'] == tail * 1000000 // rate, status(h)
        # Recovery after a genuine queue exhaustion must produce an underrun and resume.
        control(h, 3)
        write(h, rate // 5)
        time.sleep(.450)
        dry = status(h)
        assert dry['underruns'] >= 1, dry
        write(h, rate // 5)
        control(h, 5)
        time.sleep(.450)
        assert status(h)['position_us'] == 400000, status(h)
        results.append(dict(backend=backend, rate=rate, device_count=len(names), producer_stall_ms=350,
                            stall_before=before, stall_after=after, final=final, recovery=True))
        print(json.dumps(results[-1]), flush=True)
    finally:
        lib.da_close(h)
(root / f'tmp/native-callback-check-{rate}.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
