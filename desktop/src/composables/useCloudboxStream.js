import { ref } from 'vue'
import { openCloudboxStream } from '../api/cloudbox'
import { boundaryOf, createMultipartParser } from '../utils/multipartStream'

/**
 * 多久没收到任何字节就判定流卡死、断开重连。云节点画面静止时每 10 秒补发一帧,留 2.5 倍余量;
 * 半开的 TCP 连接(云节点那头早没了、这头没收到 FIN)只能靠它发现。
 */
const STALL_MS = 25000
/** 连不上 / 半路断开后的重试:2 秒起步、翻倍、30 秒封顶 —— 节点在重启时别每秒打一次 */
const RETRY_MIN_MS = 2000
const RETRY_MAX_MS = 30000
/** 节点不支持(404:旧版,或关了流):隔一分钟再探,节点升级后自动切到实时流 */
const UNSUPPORTED_RETRY_MS = 60000
/** 流活过这么久再断,算偶发(网络抖动、节点重启),退避从头算 */
const HEALTHY_MS = 10000

/**
 * 「云电脑」浏览器档的实时流:拉 /live/stream(MJPEG),切出一帧帧 JPEG 交给面板。
 *
 * <p>只管连接:什么时候该拉(可见、没暂停、在前台、看的是浏览器)由面板调 start / stop 决定;
 * 拉不到的时候(status 不是 live)面板自己退回 /live/screen 轮询。stop 会 abort 掉 fetch ——
 * 云节点要等连接断开才停 screencast,所以「不看了」必须真的断开,不能只是不显示。
 *
 * @param {object} options
 * @param {(jpeg: Uint8Array) => void} options.onFrame 收到一帧(按到达顺序,不丢不改)
 */
export function useCloudboxStream({ onFrame }) {
  /** off 没在拉 | connecting 建连中 | live 有画面 | retrying 断了、等重试 | unsupported 节点不支持 */
  const status = ref('off')

  let wanted = false
  let controller = null
  /** 每次建连 +1;旧连接的回调发现代数变了就收手(stop / 重连之后它们可能还在路上) */
  let generation = 0
  let retryTimer = null
  let stallTimer = null
  let backoff = RETRY_MIN_MS

  function start() {
    if (wanted) return
    wanted = true
    backoff = RETRY_MIN_MS
    void connect()
  }

  function stop() {
    wanted = false
    generation++
    clearTimers()
    controller?.abort()
    controller = null
    status.value = 'off'
  }

  /** 立刻重连,不走退避(「立即刷新」按钮:流看着卡住时人能手动救一下) */
  function restart() {
    if (!wanted) return
    backoff = RETRY_MIN_MS
    void connect()
  }

  async function connect() {
    clearTimers()
    controller?.abort()
    const gen = ++generation
    const ctl = new AbortController()
    controller = ctl
    status.value = 'connecting'
    let gotFrame = false
    const openedAt = Date.now()
    try {
      const response = await openCloudboxStream(ctl.signal)
      if (gen !== generation) return
      const parser = createMultipartParser(boundaryOf(response.headers.get('Content-Type')), part => {
        if (gen !== generation) return
        if (!String(part.headers['content-type'] || '').startsWith('image/')) return
        if (!gotFrame) {
          gotFrame = true
          status.value = 'live'
        }
        onFrame(part.body)
      })
      const reader = response.body.getReader()
      armStall(ctl)
      for (;;) {
        const { done, value } = await reader.read()
        if (gen !== generation) return
        if (done) break
        armStall(ctl)
        parser.push(value)
      }
      // 云节点主动收了流:浏览器离线太久被放走、或节点在停机
      throw new Error('云电脑结束了实时流')
    } catch (e) {
      // 主动 stop / 被新连接顶替:不算失败
      if (gen !== generation || !wanted) return
      clearTimers()
      controller = null
      if (e?.status === 404) {
        status.value = 'unsupported'
        schedule(UNSUPPORTED_RETRY_MS)
        return
      }
      // 跑过一阵才断的,从头退避;一上来就连不上才翻倍 —— 节点重启时不至于越等越久
      if (gotFrame && Date.now() - openedAt > HEALTHY_MS) backoff = RETRY_MIN_MS
      status.value = 'retrying'
      schedule(backoff)
      backoff = Math.min(backoff * 2, RETRY_MAX_MS)
    }
  }

  function armStall(ctl) {
    if (stallTimer) clearTimeout(stallTimer)
    stallTimer = setTimeout(() => ctl.abort(), STALL_MS)
  }

  function schedule(delay) {
    retryTimer = setTimeout(() => {
      retryTimer = null
      if (wanted) void connect()
    }, delay)
  }

  function clearTimers() {
    if (retryTimer) clearTimeout(retryTimer)
    if (stallTimer) clearTimeout(stallTimer)
    retryTimer = null
    stallTimer = null
  }

  return { status, start, stop, restart, dispose: stop }
}
