'use strict'

// No preload, renderer IPC, remote debugging port or JavaScript bridge to the game.
const { app, BrowserWindow, Menu, session } = require('electron')
const path = require('node:path')
if (process.versions.electron !== '45.8.2') {
  process.stdout.write('FM ERROR ' + Buffer.from('Unsupported Electron version').toString('base64') + '\n')
  app.exit(1)
  return
}
const frames = require('./frame.node')
const gpu = require('./gpu')
const features = require('./features')

function send(op, value = '') {
  process.stdout.write('FM ' + op + ' ' + value + '\n')
}

function text(op, value) {
  const bytes = Buffer.from(value)
  if (bytes.length > 16384) return text('ERROR', 'Page metadata is too long')
  send(op, bytes.toString('base64'))
}

function allowed(url) {
  try {
    const u = new URL(url)
    return ['https:', 'http:'].includes(u.protocol) && !u.username && !u.password
  } catch { return false }
}

function modifiers(flags) {
  return ['shift', 'control', 'alt', 'leftbuttondown', 'middlebuttondown', 'rightbuttondown']
    .filter((_, bit) => flags & (2 << bit))
}

const keys = {
  8: 'Backspace', 9: 'Tab', 13: 'Enter', 16: 'Shift', 17: 'Control', 18: 'Alt',
  20: 'CapsLock', 27: 'Escape', 32: 'Space', 33: 'PageUp', 34: 'PageDown',
  35: 'End', 36: 'Home', 37: 'Left', 38: 'Up', 39: 'Right', 40: 'Down',
  45: 'Insert', 46: 'Delete', 106: '*', 107: '+', 109: '-', 110: '.', 111: '/',
  186: ';', 187: '=', 188: ',', 189: '-', 190: '.', 191: '/', 192: '`',
  219: '[', 220: '\\', 221: ']', 222: "'"
}

function keyName(vk) {
  if (vk >= 48 && vk <= 57 || vk >= 65 && vk <= 90) return String.fromCharCode(vk).toLowerCase()
  if (vk >= 96 && vk <= 105) return String(vk - 96)
  if (vk >= 112 && vk <= 123) return 'F' + (vk - 111)
  return keys[vk]
}

function biliPage(url) {
  try {
    return ['https://www.bilibili.com', 'https://player.bilibili.com', 'https://live.bilibili.com']
      .includes(new URL(url).origin)
  } catch { return false }
}

// Runs in a private world. Input comes only from the host, never from page scripts.
// Respect the same-origin boundary, including when a player lives inside an iframe.
async function player(action, value) {
  const state = globalThis[Symbol.for('FancyMusic.player')] ??= {}
  const bili = '.bpx-player-container, .bilibili-player, #bilibili-player, .live-player-mounter, ' +
    '.live-player-ctnr, #live-player, .web-player-module-area, .web-player'
  if (action === 'watch') {
    state.enabled = !!value
    if (!state.enabled) state.tap = null
    if (state.update) return state.update()
    const buttons = '.bpx-player-ctrl-pip, .bpx-player-ctrl-mini, .bilibili-player-video-btn-pip, ' +
      '.bilibili-player-video-btn-miniplayer, .web-player-icon-pip, .web-player-icon-miniplayer'
    const label = /^(?:开启|进入|打开)?(?:画中画|小窗播放|小窗模式|小窗|迷你播放器|picture[- ]in[- ]picture)$/i
    const isButton = el => el.matches(buttons) || label.test(el.getAttribute('aria-label')?.trim()) ||
      label.test(el.getAttribute('title')?.trim())
    // Disabling desktop PiP makes some Bilibili versions omit their button entirely.
    // Supply one inside the existing controls only while no original button is present.
    const extras = new WeakMap()
    function update() {
      for (const bar of document.querySelectorAll('.bpx-player-control-bottom-right, .web-player-controller-wrap .right-area')) {
        const host = bar.closest(bili)
        let extra = extras.get(bar)
        if (!state.enabled || !host?.querySelector('video')) {
          extra?.remove()
          continue
        }
        const present = Array.from(bar.querySelectorAll(buttons + ', [title], [aria-label]')).some(isButton)
        if (present) {
          extra?.remove()
        } else if (!extra?.isConnected) {
          extra = document.createElement('button')
          extra.type = 'button'
          extra.title = '游戏小窗'
          extra.textContent = '小窗'
          extra.style.cssText = 'background:transparent;color:white;border:0;padding:0 6px;cursor:pointer;font:14px sans-serif;white-space:nowrap'
          extras.set(bar, extra)
          bar.prepend(extra)
        }
      }
    }
    state.update = update
    update()
    // Throttle scans while comments and danmaku are being inserted into the page.
    let timer
    new MutationObserver(() => {
      if (state.enabled) timer ??= setTimeout(() => { timer = null; update() }, 500)
    }).observe(document, { childList: true, subtree: true })
    window.addEventListener('click', event => {
      if (!event.isTrusted || event.button !== 0 || event.pointerType !== 'mouse') return
      state.tap = null
      for (const el of event.composedPath()) {
        if (!(el instanceof Element)) break
        if (el.matches(bili)) break
        // A CSS-only "web fullscreen" is confined to the panel. Prefer the
        // site's real fullscreen control so its layout and exit icon stay in sync.
        if (el.matches('.bpx-player-ctrl-web, .bpx-player-ctrl-full, [aria-label="网页全屏"]')) {
          const host = el.closest(bili)
          if (!host?.querySelector('video') || el.matches('[disabled], [aria-disabled=true]')) return
          const full = host.querySelector('.bpx-player-ctrl-full')
          if (el !== full) {
            event.preventDefault()
            event.stopImmediatePropagation()
            if (document.fullscreenElement) return void document.exitFullscreen().catch(() => {})
            full?.click()
          } else if (document.fullscreenElement) return
          // A player may omit its full button, or only resize its own CSS box.
          // Never grant activation from a script or a later navigation.
          setTimeout(() => {
            if (host.isConnected && !document.fullscreenElement && document.fullscreenEnabled &&
                navigator.userActivation.isActive) host.requestFullscreen().catch(() => {})
          }, full ? 200 : 0)
          return
        }
        if (!state.enabled) continue
        if (!isButton(el) && extras.get(el.parentElement) !== el) continue
        const host = el.closest(bili)
        if (!host || !host.querySelector('video') || el.matches('[disabled], [aria-disabled=true], .bpx-state-entered')) return
        event.preventDefault()
        event.stopImmediatePropagation()
        state.tap = { host, supplied: extras.get(el.parentElement) === el,
          x: event.clientX, y: event.clientY, at: performance.now() }
        break
      }
    }, true)
    return
  }
  if (action === 'request') {
    const tap = state.tap
    state.tap = null
    const scale = window.devicePixelRatio || 1
    if (!tap?.host.isConnected || performance.now() - tap.at > 750 ||
        Math.abs(tap.x * scale - value[0]) > scale || Math.abs(tap.y * scale - value[1]) > scale) return false
    state.choice = tap
    return true
  }
  if (action === 'openPip') {
    // Let the site's own rich player create its document and move its video.
    // Iframes and ordinary window.open() cannot preserve the Chromium MSE player.
    const tap = state.choice
    if (!window.documentPictureInPicture || !tap?.host.isConnected || performance.now() - tap.at > 1500) return false
    const button = tap.host.querySelector('.bpx-player-ctrl-pip:not([disabled]):not(.bpx-state-entered)')
    if (button) {
      button.click()
      return true
    }
    // Not all Bilibili visitors receive the rich PiP feature. Keep the actual
    // site controls, subscriptions, video decoder and comment layers together.
    if (!tap.supplied) return false
    const host = tap.host
    const child = await documentPictureInPicture.requestWindow({ width: 560, height: 315 })
    const placeholder = document.createComment('player')
    try {
      const doc = child.document
      for (const style of document.querySelectorAll('style, link[rel="stylesheet"]')) {
        doc.head.append(style.cloneNode(true))
      }
      const style = doc.createElement('style')
      style.textContent = 'html,body{width:100%;height:100%;margin:0;overflow:hidden;background:black}' +
        'body>:first-child{position:fixed!important;inset:0!important;width:100%!important;height:100%!important}'
      doc.head.append(style)
      host.before(placeholder)
      child.addEventListener('pagehide', () => {
        if (placeholder.isConnected) placeholder.replaceWith(host)
        window.dispatchEvent(new Event('resize'))
      }, { once: true })
      doc.body.append(host)
      return true
    } catch (error) {
      child.close()
      throw error
    }
  }
  // Reading the native child document also checks same-origin access. Bilibili
  // uses no-referrer, so the opener's URL cannot be inferred from that header.
  if (action === 'hasPip') return !!window.documentPictureInPicture?.window?.document
  if (action === 'restore') {
    const target = state.target
    state.target = state.video = state.choice = null
    // Document.fullscreenElement is the shadow host for a nested player.
    if (target && target.getRootNode().fullscreenElement === target) {
      await target.ownerDocument.exitFullscreen()
    }
    return
  }
  if (action === 'pin' && (document.fullscreenElement || !document.fullscreenEnabled)) return
  const choice = action === 'pin' && state.choice
  const selected = choice?.host?.isConnected && performance.now() - choice.at < 1500 ? choice.host : null
  if (action === 'pin') state.choice = null
  let best = state.video?.isConnected ? state.video : null
  let score = 0
  const queue = best ? [] : [selected || (state.target?.isConnected ? state.target : document)]
  for (let i = 0; i < queue.length && i < 128; i++) {
    const root = queue[i]
    for (const element of root.querySelectorAll('*')) {
      if (element.shadowRoot && queue.length < 128) queue.push(element.shadowRoot)
      if (element.localName === 'iframe' && element.contentDocument && queue.length < 128 &&
          element.checkVisibility() && element.getBoundingClientRect().width > 0) queue.push(element.contentDocument)
      if (element.localName !== 'video' || !selected && (!element.videoWidth || element.ended && action === 'pin')) continue
      if (!element.checkVisibility({ opacityProperty: true, visibilityProperty: true })) continue
      const view = element.ownerDocument.defaultView
      const r = element.getBoundingClientRect()
      const width = Math.min(view.innerWidth, r.right) - Math.max(0, r.left)
      const height = Math.min(view.innerHeight, r.bottom) - Math.max(0, r.top)
      const area = width * height * (element.paused ? 1 : 2) * (element.closest(bili) ? 2 : 1)
      if (width >= 120 && height >= 68 && area > score) {
        best = element
        score = area
      }
    }
  }
  if (action === 'status') {
    return best ? [best.videoWidth, best.videoHeight, best.currentTime, best.paused,
      best.getVideoPlaybackQuality().totalVideoFrames, best.volume, best.readyState] : []
  }
  if (action === 'pin') {
    if (!best) return
    // Keep on-page captions, danmaku and player buttons where they share a player container.
    const target = selected || best.closest(bili + ', #movie_player, .html5-video-player, .video-js') || best
    state.target = target
    state.video = best
    try {
      await target.requestFullscreen()
      if (state.target !== target && target.getRootNode().fullscreenElement === target) {
        await target.ownerDocument.exitFullscreen()
      }
    } catch {
      if (state.target === target) state.target = state.video = null
    }
    return
  }
  const media = best || document.querySelector('audio')
  if (!media) return
  if (action === 'toggle') {
    if (media.paused) await media.play()
    else media.pause()
  } else if (action === 'seek' && Number.isFinite(media.duration)) {
    media.currentTime = Math.max(0, Math.min(media.duration, media.currentTime + value))
  } else if (action === 'volume') {
    media.volume = Math.max(0, Math.min(1, media.volume + value))
    if (value > 0) media.muted = false
  }
}

const tabs = new Map()
const limit = 8
let active, nextId = 1, opening = false
let width = 1024, height = 640, visible = true, focused = false
let closing = false, canPin = false

// Minecraft can deliver a tick's worth of notches in one IPC read or a single
// large delta. Chromium coalesces back-to-back wheel events. A site which
// consumes each event as one step then moves just once for a whole burst.
const wheelInterval = 18
// Short bursts benefit from one step per frame on scripted pages. A free-spin
// wheel can feed more than ten notches per tick: drain that backlog over the
// next few frames instead of spreading every new tick across another 275 ms.
const wheelBudget = 275, fastWheelBudget = 3 * wheelInterval
let wheelBurst
function endWheel(flush = false) {
  const burst = wheelBurst
  if (!burst) return
  wheelBurst = null
  clearTimeout(burst.timer)
  clearTimeout(burst.idle)
  if (flush && burst.delta && !burst.view.isDestroyed()) sendWheel(burst, burst.delta)
}

function sendWheel({ view, x, y, flags }, deltaY) {
  view.sendInputEvent({ type: 'mouseWheel', x, y, deltaX: 0, deltaY,
    wheelTicksY: deltaY / 120, hasPreciseScrollingDeltas: true, modifiers: modifiers(flags) })
}

function stepWheel() {
  const burst = wheelBurst
  if (!burst || burst.view.isDestroyed()) return endWheel()
  if (!burst.delta) {
    if (!burst.fast) return endWheel()
    // Keep fast mode for the next game tick without delaying its first event.
    burst.timer = null
    burst.idle = setTimeout(() => endWheel(), 100)
    return
  }
  // Dispatch the leading event immediately. Preserve the total pixel distance,
  // including sub-notch deltas, but never queue a long tail after release.
  const slots = Math.max(1, Math.min(10, Math.ceil((burst.until - performance.now()) / wheelInterval)))
  const remaining = Math.abs(burst.delta)
  const step = Math.min(remaining, 120 * Math.ceil(remaining / (120 * slots)))
  const delta = Math.sign(burst.delta) * step
  burst.delta -= delta
  sendWheel(burst, delta)
  burst.timer = setTimeout(stepWheel, wheelInterval)
}

function wheel(view, x, y, delta, flags) {
  if (!Number.isInteger(delta) || !delta || !visible) return
  if (wheelBurst && (wheelBurst.view !== view || wheelBurst.x !== x || wheelBurst.y !== y ||
      wheelBurst.flags !== flags || wheelBurst.direction !== Math.sign(delta))) endWheel(true)
  if (!wheelBurst) wheelBurst = { view, x, y, flags, direction: Math.sign(delta), delta: 0 }
  if (!wheelBurst.delta) {
    wheelBurst.travel = 0
    clearTimeout(wheelBurst.idle)
  }
  wheelBurst.travel += Math.abs(delta)
  wheelBurst.delta += delta
  wheelBurst.fast ||= wheelBurst.travel > 10 * 120 || Math.abs(delta) < 120
  wheelBurst.until = performance.now() + (wheelBurst.fast ? fastWheelBudget : wheelBudget)
  if (!wheelBurst.timer) stepWheel()
}

function close(code = 0) {
  if (closing) return
  endWheel()
  closing = true
  for (const tab of tabs.values()) if (!tab.win.isDestroyed()) tab.win.destroy()
  // Persist ordinary website preferences and persistent cookies on a clean exit.
  if (!code && app.isReady()) {
    session.defaultSession.flushStorageData()
    session.defaultSession.cookies.flushStore().finally(() => app.exit(code))
    setTimeout(() => app.exit(code), 1500).unref()
  } else app.exit(code)
}

function fail(error) {
  if (closing) return
  text('ERROR', String(error.message || error).slice(0, 240))
  close(1)
}

process.stdout.on('error', () => close(1))
process.on('uncaughtException', fail)
process.on('unhandledRejection', fail)
app.enableSandbox()
app.commandLine.appendSwitch('force-device-scale-factor', '1')
const profile = app.commandLine.getSwitchValue('fm-profile')
const mapping = app.commandLine.getSwitchValue('fm-map')
if (!path.isAbsolute(profile) || !path.isAbsolute(mapping)) {
  app.exit(1)
} else {
  app.setPath('userData', profile)
  frames.open(mapping)
  app.whenReady().then(start).catch(fail)
}

async function start() {
  Menu.setApplicationMenu(null)
  app.on('window-all-closed', () => { if (!closing) close() })
  const ses = session.defaultSession
  ses.setPermissionCheckHandler((_, permission) => permission === 'fullscreen')
  ses.setPermissionRequestHandler((_, permission, reply) => reply(permission === 'fullscreen'))
  ses.setDevicePermissionHandler(() => false)
  ses.setDisplayMediaRequestHandler((_, reply) => reply({}))
  ses.on('will-download', event => event.preventDefault())
  // Keep the OS picture-in-picture window from stealing focus on Bilibili.
  ses.webRequest.onHeadersReceived((details, reply) => {
    if (!['mainFrame', 'subFrame'].includes(details.resourceType) || !biliPage(details.url)) return reply({})
    const headers = details.responseHeaders || {}
    const key = Object.keys(headers).find(k => k.toLowerCase() === 'permissions-policy') || 'Permissions-Policy'
    headers[key] = [...(headers[key] || []), 'picture-in-picture=()']
    reply({ responseHeaders: headers })
  })
  ses.webRequest.onBeforeRequest((details, reply) => {
    const url = details.url
    reply({ cancel: url.startsWith('file:') ||
      (details.resourceType === 'mainFrame' && url !== 'about:blank' && !allowed(url)) })
  })

  await openTab()
  send('CAPS', 'tabs media find zoom icons open context tabaudio')
  send('READY', 'electron')
  let pending = ''
  setInterval(() => {
    if (closing) return
    const chunk = frames.readCommands()
    if (chunk === null) return close()
    if (!chunk) return
    const lines = (pending + chunk).split('\n')
    pending = lines.pop()
    if (pending.length > 32768) return close(1)
    for (const line of lines) dispatch(line.trimEnd())
  }, 8)
}

function reportTabs() {
  if (!active || closing) return
  const encode = s => Buffer.from(s).toString('base64')
  const entries = Array.from(tabs.values(), ({ id, wc }) =>
    [id, encode(wc.getTitle().slice(0, 120)), encode(wc.getURL().length > 768 ? '' : wc.getURL())].join(':'))
  send('TABS', [active.id, ...entries].join(' '))
}

function audio() {
  if (closing) return
  let playing = false
  const states = []
  for (const tab of tabs.values()) {
    if (tab.wc.isDestroyed()) continue
    const child = tab.pip?.child
    const audible = !tab.muted && (tab.wc.isCurrentlyAudible() ||
      (child && !child.isDestroyed() && child.webContents.isCurrentlyAudible()))
    if (audible) playing = true
    if (audible || tab.muted) states.push(tab.id + (tab.muted ? ':muted' : ':playing'))
  }
  // Keep the original aggregate signal for the game's music arbiter.
  send('TAB_AUDIO', states.join(' '))
  send('AUDIBLE', playing ? 1 : 0)
}

function muteTab(tab, mute) {
  if (!tab || tab.wc.isDestroyed()) return
  tab.muted = mute
  tab.wc.setAudioMuted(mute)
  const child = tab.pip?.child
  if (child && !child.isDestroyed()) child.webContents.setAudioMuted(mute)
  audio()
}

function watch(tab, enabled) {
  if (!tab || !biliPage(tab.wc.getURL())) return
  if (!enabled) tab.press = null
  control(tab.wc, 'watch', enabled ? 1 : 0)
}

function select(tab) {
  if (!tab || tab === active) return
  endWheel()
  if (active) {
    stopPip(active)
    watch(active, false)
    // Hidden tabs stop producing game textures but retain their own audio state.
    active.wc.stopPainting()
    active.win.blurWebView()
  }
  active = tab
  watch(tab, canPin)
  const { win, wc } = tab
  win.setContentSize(width, height)
  if (focused) win.focusOnWebView()
  if (visible) { wc.startPainting(); wc.invalidate() } else wc.stopPainting()
  text('URL', wc.getURL())
  text('TITLE', wc.getTitle().slice(0, 512))
  send('FULLSCREEN', tab.fullscreen ? 1 : 0)
  send('LOADING', wc.isLoading() ? 1 : 0)
  reportTabs()
  features.select(tab)
  audio()
}

function remove(tab) {
  if (!tab || !tabs.has(tab.id)) return
  stopPip(tab)
  const order = Array.from(tabs.values())
  const i = order.indexOf(tab)
  tabs.delete(tab.id)
  if (active === tab) {
    active = null
    select(order[i + 1] || order[i - 1])
  } else { reportTabs(); audio() }
  if (!tab.win.isDestroyed()) tab.win.destroy()
  if (!tabs.size) close()
}

function navigate(wc, url) {
  if (!allowed(url)) return text('ERROR', 'Only HTTP and HTTPS pages are supported')
  wc.loadURL(url).catch(() => {}) // did-fail-load reports main-frame failures.
}

// Electron 45.8.2 maps Chromium's Document PiP disposition to 'other'. Its
// built-in -add-new-contents listener then discards the new document, even
// after setWindowOpenHandler has accepted it. Only adapt that one approved,
// blank child. Leave all preferences and window construction to Electron.
function installPip(tab) {
  const { wc } = tab
  const event = '-add-new-contents'
  const handlers = wc.listeners(event)
  if (handlers.length !== 1) return
  const original = handlers[0]
  wc.removeListener(event, original)
  wc.on(event, function (e, child, disposition, ...rest) {
    if (disposition === 'other' && tab.pendingChild && child.isOffscreen()) disposition = 'new-window'
    return original.call(this, e, child, disposition, ...rest)
  })
  wc.on('did-create-window', (child, details) => {
    const request = tab.pendingChild
    tab.pendingChild = null
    if (!request || request !== tab.pinRequest || active !== tab || !child.webContents.isOffscreen() ||
        details.url !== 'about:blank' || child.isVisible()) return child.destroy()
    const pip = tab.pip = { child, ready: false, stopping: false, misses: 0 }
    const view = child.webContents
    const valid = () => !closing && active === tab && tab.pip === pip && !pip.stopping &&
      !child.isDestroyed() && !view.isDestroyed()
    const failed = () => {
      if (valid()) stopPip(tab, !pip.ready)
    }
    view.setWindowOpenHandler(() => ({ action: 'deny' }))
    view.on('will-navigate', event => event.preventDefault())
    view.on('will-redirect', event => event.preventDefault())
    view.on('will-prevent-unload', event => event.preventDefault())
    view.on('render-process-gone', failed)
    view.on('audio-state-changed', audio)
    view.setAudioMuted(tab.muted)
    child.once('closed', () => {
      if (wheelBurst?.view === view) endWheel()
      clearInterval(pip.interval)
      clearTimeout(pip.timeout)
      clearTimeout(pip.forceClose)
      if (tab.pip !== pip) return
      tab.pip = null
      if (pip.ready && !closing) send('DOCPIP', 0)
      audio()
      if (closing || active !== tab || wc.isDestroyed()) return
      if (visible) { wc.startPainting(); wc.invalidate() }
      if (focused && !tab.win.isDestroyed()) tab.win.focusOnWebView()
      if (!pip.ready && (!pip.stopping || pip.fallback)) control(wc, 'pin')
    })
    pip.timeout = setTimeout(failed, 2200)
    async function capture() {
      const size = pip.size
      if (!valid() || pip.busy || !visible || !size?.applied) return
      pip.busy = true
      try {
        const image = await view.capturePage()
        if (!valid() || !visible || size !== pip.size) return
        if (!gpu.pipBitmap(image, !pip.ready)) return
        pip.misses = 0
        if (!pip.ready) {
          clearTimeout(pip.timeout)
          pip.ready = true
          wc.stopPainting()
          if (focused) child.focusOnWebView()
          send('DOCPIP', 1)
          audio()
        }
      } catch {
        // A compositor surface can be retired during a readback (UnknownVizError).
        // Keep the last frame and retry on the next timer tick. A dead renderer
        // still closes immediately via render-process-gone.
        if (valid() && visible && size === pip.size && ++pip.misses >= 6) failed()
      }
      finally { pip.busy = false }
    }
    async function prepare() {
      // The hidden PiP child initially has a 0x0 viewport. Give its compositor
      // a real size without showing or activating a desktop window.
      view.debugger.attach()
      await view.debugger.sendCommand('Page.setInterceptFileChooserDialog', { enabled: true, cancel: true })
      if (!valid()) return
      await sizePip(pip, 560, 315)
      if (!valid()) return
      const native = await control(wc, 'hasPip')
      if (!native || !valid()) return failed()
      pip.interval = setInterval(capture, 1000 / 30)
    }
    prepare().catch(failed)
  })
  tab.supportsPip = true
}

async function sizePip(pip, w, h) {
  if (pip.size?.w === w && pip.size.h === h) return
  const size = pip.size = { w, h, applied: false }
  await pip.child.webContents.debugger.sendCommand('Emulation.setDeviceMetricsOverride', {
    width: w, height: h, deviceScaleFactor: 1, mobile: false
  })
  size.applied = true
}

function stopPip(tab, fallback = false) {
  tab.authorized = tab.pinRequest = tab.pendingChild = null
  const pip = tab.pip
  if (!pip || pip.child.isDestroyed()) return
  pip.fallback = fallback
  if (pip.stopping) return
  pip.stopping = true
  clearInterval(pip.interval)
  clearTimeout(pip.timeout)
  // A normal close lets the site restore its own video and controls in pagehide.
  pip.forceClose = setTimeout(() => { if (!pip.child.isDestroyed()) pip.child.destroy() }, 1000)
  pip.child.close()
}

async function pinVideo(tab) {
  if (tab.pip || tab.pinRequest) return
  const { wc } = tab
  const grant = tab.authorized
  tab.authorized = null
  if (!tab.supportsPip || !grant || performance.now() - grant.at > 1500 ||
      wc.getURL() !== grant.url || !biliPage(grant.url)) return control(wc, 'pin')
  const request = tab.pinRequest = { url: wc.getURL(), expires: performance.now() + 650 }
  const clicked = await control(wc, 'openPip')
  if (clicked && !tab.pip) await new Promise(resolve => setTimeout(resolve, 350))
  if (request !== tab.pinRequest) return
  tab.pinRequest = tab.pendingChild = null
  if (!closing && active === tab && !tab.pip && wc.getURL() === request.url) control(wc, 'pin')
}

async function openTab(url) {
  if (opening || tabs.size >= limit || closing) return
  opening = true
  const win = new BrowserWindow({
    width, height, show: false, frame: false, useContentSize: true,
    enableLargerThanScreen: true,
    webPreferences: {
      offscreen: gpu.offscreen, backgroundThrottling: false, sandbox: true, contextIsolation: true,
      nodeIntegration: false, webviewTag: false, webSecurity: true, navigateOnDragDrop: false,
      disableDialogs: true, disableHtmlFullscreenWindowResize: true, spellcheck: false
    }
  })
  const wc = win.webContents
  const tab = { id: nextId++, wc, win, fullscreen: false, muted: false }
  features.attach(tab, send, url => openTab(url).catch(fail))
  installPip(tab)
  const current = () => !closing && active === tab
  win.on('closed', () => { if (!closing) remove(tab) })
  wc.setWindowOpenHandler(({ url, disposition, frameName, features, referrer }) => {
    const request = tab.pinRequest
    if (current() && request && !tab.pendingChild && !tab.pip && performance.now() < request.expires &&
        wc.getURL() === request.url && disposition === 'other' && url === 'about:blank' &&
        !frameName && !features && (!referrer?.url ||
          allowed(referrer.url) && new URL(referrer.url).origin === new URL(request.url).origin)) {
      tab.pendingChild = request
      return { action: 'allow', overrideBrowserWindowOptions: {
        width: 560, height: 315, show: false, frame: false, useContentSize: true,
        webPreferences: { offscreen: true, sandbox: true, contextIsolation: true, nodeIntegration: false,
          webSecurity: true, webviewTag: false, disableDialogs: true, navigateOnDragDrop: false, backgroundThrottling: false }
      } }
    }
    if (current() && ['foreground-tab', 'background-tab'].includes(disposition) && allowed(url)) {
      setImmediate(() => { if (current()) openTab(url).catch(fail) })
    }
    return { action: 'deny' }
  })
  function restrict(event) {
    if (event.isMainFrame && event.url !== 'about:blank' && !allowed(event.url)) event.preventDefault()
  }
  function address() {
    if (current()) text('URL', wc.getURL())
    if (tabs.has(tab.id)) reportTabs()
  }
  wc.on('will-frame-navigate', restrict)
  wc.on('will-redirect', restrict)
  wc.on('will-prevent-unload', event => event.preventDefault())
  wc.on('did-navigate', () => {
    if (current()) endWheel()
    stopPip(tab)
    address()
  })
  wc.on('dom-ready', () => { if (current()) watch(tab, canPin) })
  wc.on('did-navigate-in-page', (_, url, main) => { if (main) address() })
  wc.on('page-title-updated', (_, title) => {
    if (current()) text('TITLE', title.slice(0, 512))
    if (tabs.has(tab.id)) reportTabs()
  })
  wc.on('did-start-loading', () => { if (current()) send('LOADING', 1) })
  wc.on('did-stop-loading', () => { if (current()) send('LOADING', 0) })
  wc.on('did-fail-load', (_, code, reason, url, main) => {
    if (current() && main && code !== -3) text('ERROR', reason || 'Navigation failed')
  })
  wc.on('render-process-gone', () => { if (current()) text('ERROR', 'Renderer stopped, reload the page') })
  wc.on('audio-state-changed', audio)
  wc.on('enter-html-full-screen', () => {
    tab.fullscreen = true
    if (current()) send('FULLSCREEN', 1)
  })
  wc.on('leave-html-full-screen', () => {
    tab.fullscreen = false
    if (current()) send('FULLSCREEN', 0)
    if (!closing) control(wc, 'restore')
  })
  wc.setFrameRate(30)
  gpu.attach(wc, () => current() && !tab.pip?.ready)
  await wc.loadURL('about:blank')
  wc.debugger.attach()
  await wc.debugger.sendCommand('Page.setInterceptFileChooserDialog', { enabled: true, cancel: true })
  if (closing) return win.destroy()
  tabs.set(tab.id, tab)
  opening = false
  select(tab)
  if (url) navigate(wc, url)
}

// No string from a webpage is included in the script. Only fixed actions and finite numbers.
function control(wc, action, value = 0) {
  const code = '(' + player.toString() + ')(' + JSON.stringify(action) + ',' + JSON.stringify(value) + ')'
  const gesture = action === 'pin' || action === 'toggle' || action === 'openPip'
  return wc.executeJavaScriptInIsolatedWorld(1001, [{ code }], gesture)
    .then(result => {
      if (action === 'status' && (wc === active?.wc || wc === active?.pip?.child.webContents)) {
        send('VIDEO', JSON.stringify(result))
      }
      return result
    })
    .catch(() => {}) // Navigation or a page rejecting fullscreen leaves the whole page visible.
}

// Neither fullscreen events nor a page message can create a HUD. Match an isolated-world
// trusted click to one actual left-button press/release from the active game panel.
function requestPin(tab, x, y, up) {
  const { wc } = tab
  if (!canPin || !visible || !focused || !biliPage(wc.getURL())) return
  if (!up) {
    tab.press = { x, y, url: wc.getURL(), at: performance.now() }
    return
  }
  const press = tab.press
  tab.press = null
  if (!press || Math.abs(press.x - x) > 5 || Math.abs(press.y - y) > 5) return
  const valid = () => !closing && active === tab && canPin && visible && focused &&
    performance.now() - press.at < 1250 && wc.getURL() === press.url
  // Chromium dispatches input asynchronously. Allow the renderer to deliver the click first.
  setTimeout(async () => {
    if (valid() && await control(wc, 'request', [x, y]) && valid()) {
      tab.authorized = press
      send('REQUESTPIN', tab.id)
    }
  }, 50)
}

function dispatch(line) {
  if (closing || !active) return
  if (line.length > 32768) return close(1)
  const { wc, win, pip } = active
  const child = pip?.ready && !pip.stopping && !pip.child.isDestroyed() ? pip.child : null
  const view = child ? child.webContents : wc
  const history = wc.navigationHistory
  const input = e => view.sendInputEvent(e)
  const [op, ...args] = line.split(' ')
  if (wheelBurst) {
    if (op === 'BUTTON' || op === 'KEY' || op === 'ZOOM') endWheel(true)
    else if (['NAV', 'VISIBLE', 'FOCUS', 'PINVIDEO', 'RESTORE', 'SIZE', 'BACK', 'FORWARD', 'RELOAD'].includes(op)) endWheel()
  }
  if (features.dispatch(active, op, args)) return
  if (op === 'OPEN') {
    const url = Buffer.from(args[0] || '', 'base64').toString('utf8')
    if (url.length <= 8192 && allowed(url)) openTab(url).catch(fail)
    else text('ERROR', 'Only HTTP and HTTPS pages are supported')
    return
  }
  if (op === 'NAV') return navigate(wc, Buffer.from(args[0], 'base64').toString('utf8'))
  if (op === 'TEXT') return view.insertText(Buffer.from(args[0], 'base64').toString('utf8')).catch(() => {})
  const [a, b, c, d, e, f] = args.map(Number)
  switch (op) {
    case 'NEW': openTab().catch(fail); break
    case 'TAB': select(tabs.get(a)); break
    case 'DROP': remove(tabs.get(a)); break
    case 'CPU': gpu.fallback(); break
    case 'CANPIN':
      if (canPin !== !!a) { canPin = !!a; watch(active, canPin) }
      break
    case 'MEDIA':
      if (['volume', 'seek', 'toggle', 'status'].includes(args[0]) && Number.isFinite(b)) control(view, args[0], b)
      break
    case 'MUTE': muteTab(active, !!a); break
    case 'TABMUTE': muteTab(tabs.get(a), !!b); break
    case 'PINVIDEO': pinVideo(active).catch(fail); break
    case 'RESTORE': stopPip(active); control(wc, 'restore'); break
    case 'VISIBLE':
      visible = !!a
      if (visible) { view.startPainting(); view.invalidate() } else view.stopPainting()
      break
    case 'FOCUS':
      focused = !!a
      if (focused) (child || win).focusOnWebView()
      else (child || win).blurWebView()
      break
    case 'SIZE':
      if (a > 0 && a <= 1920 && b > 0 && b <= 1080) {
        width = a
        height = b
        if (child) sizePip(pip, width, height).catch(() => {
          if (active?.pip === pip && pip.size.w === a && pip.size.h === b) stopPip(active)
        })
        else win.setContentSize(width, height)
      }
      break
    case 'CLOSE': return close()
    case 'BACK': if (history.canGoBack()) history.goBack(); break
    case 'FORWARD': if (history.canGoForward()) history.goForward(); break
    case 'STOP': wc.stop(); break
    case 'RELOAD': wc.reload(); break
    case 'EXITFULL':
      input({ type: 'keyDown', keyCode: 'Escape' })
      input({ type: 'keyUp', keyCode: 'Escape' })
      break
    case 'MOVE':
      input({ type: d ? 'mouseLeave' : 'mouseMove', x: a, y: b, modifiers: modifiers(c) })
      break
    case 'WHEEL':
      wheel(view, a, b, c, d)
      break
    case 'BUTTON':
      input({ type: d ? 'mouseUp' : 'mouseDown', x: a, y: b, button: ['left', 'right', 'middle'][c],
        clickCount: e, modifiers: modifiers(f) })
      if (c === 0 && !child) requestPin(active, a, b, d)
      break
    case 'KEY': {
      const keyCode = keyName(a)
      if (keyCode) input({ type: b ? 'keyDown' : 'keyUp', keyCode, modifiers: modifiers(c) })
      break
    }
    case 'CHAR':
      if (a > 127) view.insertText(String.fromCharCode(a)).catch(() => {})
      else input({ type: 'char', keyCode: String.fromCharCode(a), modifiers: modifiers(b) })
      break
  }
}
