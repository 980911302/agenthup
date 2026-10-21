/**
 * multipart/x-mixed-replace(MJPEG)的增量解析:把 fetch 读到的字节块喂进来,按段吐出 {headers, body}。
 *
 * 按标准切:分隔线 `--boundary`,段头与正文之间一个空行,正文末尾的 CRLF 属于下一条分隔线。
 * 云节点的写法(见 cloudbox-server 的 MjpegWriter)是「每帧之后紧跟下一段的分隔线 + 段头」,
 * 所以一帧的最后一个字节到了,它的分隔线也就到了 —— 这里读到分隔线就交出上一段,不必等下一帧。
 */

const CR = 13
const LF = 10
const DASH = 45
const HEADER_END = new Uint8Array([CR, LF, CR, LF])

/** 从 Content-Type 里取 boundary;取不到返回空串 */
export function boundaryOf(contentType) {
  const match = /boundary="?([^";,\s]+)"?/i.exec(contentType || '')
  return match ? match[1] : ''
}

/**
 * @param {string} boundary 分隔符(不含前导 `--`)
 * @param {(part: {headers: Record<string, string>, body: Uint8Array}) => void} onPart 每收完一段调一次
 * @returns {{push: (chunk: Uint8Array) => void, readonly ended: boolean}}
 */
export function createMultipartParser(boundary, onPart) {
  if (!boundary) throw new Error('multipart 响应缺少 boundary')
  const delimiter = new TextEncoder().encode(`--${boundary}`)
  let buffer = new Uint8Array(0)
  /** 当前这一段(分隔线之后)在 buffer 里的起点;-1 = 还没见到第一条分隔线 */
  let partStart = -1
  /** 下次从哪儿开始找分隔线:已经扫过的大段 JPEG 不再重扫 */
  let scanFrom = 0
  let ended = false

  function push(chunk) {
    if (ended || !chunk?.length) return
    buffer = concat(buffer, chunk)
    for (;;) {
      const at = indexOf(buffer, delimiter, scanFrom)
      if (at < 0) {
        // 末尾可能卡着半条分隔线:往回退一点,下次连着新数据一起找
        scanFrom = Math.max(partStart < 0 ? 0 : partStart, buffer.length - delimiter.length + 1)
        break
      }
      const after = at + delimiter.length
      if (after + 2 > buffer.length) {
        // 分隔线后面是 "--"(流结束)还是 CRLF(下一段)还看不出来,等下一块
        scanFrom = at
        break
      }
      if (partStart >= 0) emit(buffer.subarray(partStart, at))
      if (buffer[after] === DASH && buffer[after + 1] === DASH) {
        ended = true
        break
      }
      partStart = after
      scanFrom = after
    }
    // buffer 只留还没收完的那一段:交出去的帧不能一直攒在这里。还没进第一段时留住
    // 末尾可能是分隔线开头的那一截 —— 也不能越过 scanFrom:正等着看后两个字节的那条分隔线在那儿
    const keep = partStart >= 0
      ? partStart
      : Math.min(scanFrom, Math.max(0, buffer.length - delimiter.length))
    if (keep > 0) {
      buffer = buffer.slice(keep)
      scanFrom = Math.max(0, scanFrom - keep)
      if (partStart >= 0) partStart -= keep
    }
  }

  /** segment = CRLF + 段头 + 空行 + 正文 + CRLF */
  function emit(segment) {
    const start = segment[0] === CR && segment[1] === LF ? 2 : 0
    const headerEnd = indexOf(segment, HEADER_END, start)
    if (headerEnd < 0) return
    const headers = parseHeaders(new TextDecoder().decode(segment.subarray(start, headerEnd)))
    let end = segment.length
    if (end - (headerEnd + 4) >= 2 && segment[end - 2] === CR && segment[end - 1] === LF) end -= 2
    onPart({ headers, body: segment.subarray(headerEnd + 4, end) })
  }

  return {
    push,
    get ended() {
      return ended
    }
  }
}

function parseHeaders(text) {
  const headers = {}
  for (const line of text.split('\r\n')) {
    const colon = line.indexOf(':')
    if (colon > 0) headers[line.slice(0, colon).trim().toLowerCase()] = line.slice(colon + 1).trim()
  }
  return headers
}

function concat(a, b) {
  if (!a.length) return b
  const out = new Uint8Array(a.length + b.length)
  out.set(a)
  out.set(b, a.length)
  return out
}

/** 字节串查找:先用原生 indexOf 找首字节,再逐字节比对 */
function indexOf(haystack, needle, from = 0) {
  const first = needle[0]
  const last = haystack.length - needle.length
  for (let i = haystack.indexOf(first, from); i !== -1 && i <= last; i = haystack.indexOf(first, i + 1)) {
    let j = 1
    while (j < needle.length && haystack[i + j] === needle[j]) j++
    if (j === needle.length) return i
  }
  return -1
}
