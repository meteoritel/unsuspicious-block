"""采集完成帧并校验截图证据。"""
import json
import struct
import zlib

from .autojs import ProbeError
from .verdicts import wait_for


def capture_frame(case, path, *, timeout=45):
    client = case.client
    case.action('client', f'Probe.capture({json.dumps(str(path))})')
    result = wait_for(lambda: client.evaluate('Probe.captureResult()'), lambda value: value is not None, timeout)
    verify_png(path, result)
    return dict(result, source='ui-kit')


def capture_f2(directory, path, *, press, timeout):
    previous = set(directory.glob('*.png'))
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
    decoder = zlib.decompressobj()
    block_size = 64 * 1024
    decoded = 0
    stride = 0

    with path.open('rb') as stream:
        def read_exact(size):
            block = stream.read(size)
            if len(block) != size:
                raise ProbeError(f'PNG 块截断: {path}')
            return block

        if read_exact(8) != b'\x89PNG\r\n\x1a\n':
            raise ProbeError(f'PNG 签名无效: {path}')
        while True:
            length, kind = struct.unpack('>I4s', read_exact(8))
            crc = zlib.crc32(kind)
            if kind == b'IHDR':
                if length != 13:
                    raise ProbeError(f'PNG IHDR 无效: {path}')
                header = read_exact(length)
                width, height, depth, color, compression, filtering, interlace = struct.unpack('>IIBBBBB', header)
                if depth != 8 or color not in (2, 6) or (compression, filtering, interlace) != (0, 0, 0):
                    raise ProbeError(f'截图需为非交错 RGB/RGBA PNG: {path}')
                stride = width * (3 if color == 2 else 4) + 1
                crc = zlib.crc32(header, crc)
                length = 0

            while length:
                block = read_exact(min(length, block_size))
                length -= len(block)
                crc = zlib.crc32(block, crc)
                if kind != b'IDAT':
                    continue
                if not stride:
                    raise ProbeError(f'PNG IHDR 无效: {path}')
                while block:
                    try:
                        pixels = decoder.decompress(block, block_size)
                    except zlib.error as error:
                        raise ProbeError(f'PNG 像素压缩无效: {path}') from error
                    # 行首过滤器可能横跨多个压缩块，按已解压的绝对偏移定位。
                    if any(code > 4 for code in pixels[-decoded % stride::stride]):
                        raise ProbeError(f'PNG 像素行无效: {path}')
                    decoded += len(pixels)
                    block = decoder.unconsumed_tail

            if crc != struct.unpack('>I', read_exact(4))[0]:
                raise ProbeError(f'PNG CRC 错误: {path}')
            if kind == b'IEND':
                break

    if not stride or not width or not height or not decoder.eof or decoded != height * stride:
        raise ProbeError(f'PNG 像素无效: {path}')
    return [width, height]
