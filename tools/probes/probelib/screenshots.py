"""采集完成帧并校验截图证据。"""
import json
import struct
import zlib

from .autojs import ProbeError
from .verdicts import wait_for


def capture_frame(case, path, *, timeout=45):
    client = case.client
    with case.runtime.metrics.measure('client.screenshot'):
        case.action('client', f'Probe.capture({json.dumps(str(path))})')
        result = wait_for(lambda: client.evaluate('Probe.captureResult()'), lambda value: value is not None, timeout)
        verify_png(path, result)
    return dict(result, source='ui-kit')


def capture_f2(directory, path, *, timeout=180, press=None):
    previous = set(directory.glob('*.png'))
    if press is None:
        print('请在游戏窗口按 F2 截取当前画面。', flush=True)
        receipt = {}
    else:
        receipt = press()

    def read_new_png():
        new = set(directory.glob('*.png')) - previous
        if len(new) > 1:
            raise ProbeError('本次 F2 截图有多个文件，请重新运行并只按一次 F2')
        if not new:
            return None
        source = new.pop()
        try:
            dimensions = png_dimensions(source)
        except (ProbeError, PermissionError) as error:
            return error  # F2 直接写目标文件，超时保留最后一次读取错误。
        return source, dimensions

    source, (width, height) = wait_for(read_new_png, lambda value: isinstance(value, tuple), timeout)
    # F2 原件移入证据目录，留在客户端目录的额外帧按未绑定现场单独复核。
    source.rename(path)
    return dict(receipt, source='minecraft-f2', path=str(path), width=width, height=height)


def verify_png(path, result):
    expected = [result['width'], result['height']]
    actual = png_dimensions(path)
    if actual != expected:
        raise ProbeError(f'PNG 尺寸与帧回执不一致: {path}, expected={expected}, actual={actual}')


def png_dimensions(path):
    data = path.read_bytes()
    if data[:8] != b'\x89PNG\r\n\x1a\n':
        raise ProbeError(f'PNG 签名无效: {path}')
    offset, compressed, dimensions, channels, ended = 8, bytearray(), None, 0, False
    while offset < len(data):
        if len(data) - offset < 12:
            raise ProbeError(f'PNG 数据截断: {path}')
        length = struct.unpack_from('>I', data, offset)[0]
        if offset + length + 12 > len(data):
            raise ProbeError(f'PNG 块截断: {path}')
        kind = data[offset + 4:offset + 8]
        content = data[offset + 8:offset + 8 + length]
        crc = struct.unpack_from('>I', data, offset + 8 + length)[0]
        if zlib.crc32(kind + content) != crc:
            raise ProbeError(f'PNG CRC 错误: {path}')
        if kind == b'IHDR':
            if length != 13:
                raise ProbeError(f'PNG IHDR 无效: {path}')
            dimensions = list(struct.unpack_from('>II', content))
            depth, color, compression, filtering, interlace = content[8:]
            if depth != 8 or color not in (2, 6) or (compression, filtering, interlace) != (0, 0, 0):
                raise ProbeError(f'截图需为非交错 RGB/RGBA PNG: {path}')
            channels = 3 if color == 2 else 4
        if kind == b'IDAT':
            compressed.extend(content)
        offset += length + 12
        if kind == b'IEND':
            ended = True
            break
    if dimensions is None or min(dimensions) <= 0 or not ended:
        raise ProbeError(f'PNG 像素无效: {path}')
    try:
        pixels = zlib.decompress(compressed)
    except zlib.error as error:
        raise ProbeError(f'PNG 像素压缩无效: {path}') from error
    stride = dimensions[0] * channels + 1
    if len(pixels) != dimensions[1] * stride or any(pixels[row * stride] > 4 for row in range(dimensions[1])):
        raise ProbeError(f'PNG 像素行无效: {path}')
    return dimensions

