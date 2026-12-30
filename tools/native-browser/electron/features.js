'use strict'

const levels = [25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400, 500]
let selected
let focused = false, visible = true, menuId = 0

function dismissMenu(tab) {
  const state = tab.features
  if (state.menu) clearTimeout(state.menu.timer)
  state.menu = state.rightPress = null
}

function webLink(value) {
  if (!value || value.length > 8192 || /[\x00-\x1f\\]/.test(value)) return false
  try {
    const url = new URL(value)
    return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password
  } catch { return false }
}

// Chromium only emits context-menu when the page has not handled the right click itself.
function showMenu(tab, params) {
  const { wc, features: state } = tab
  const press = state.rightPress
  dismissMenu(tab)
  if (!press || tab !== selected || tab.pip || !focused || !visible || wc.isDestroyed() ||
      performance.now() - press.at > 1500 || Math.abs(press.x - params.x) > 5 || Math.abs(press.y - params.y) > 5 ||
      press.url !== wc.getURL() || !webLink(press.url) || params.menuSourceType !== 'mouse') return
  const frame = params.frame
  if (!frame || frame.isDestroyed() || frame.detached || frame.top !== wc.mainFrame) return
  const password = params.formControlType === 'input-password'
  const edit = params.editFlags
  const history = wc.navigationHistory
  const link = !password && webLink(params.linkURL) ? Buffer.from(params.linkURL).toString('base64') : '-'
  // Keep selection text out of the game protocol. Avoid offering to search editable form data.
  const selection = !password && !params.isEditable && edit.canCopy && state.openTab &&
    params.selectionText.length <= 512 ? params.selectionText.trim() : ''
  const flags = (!password && params.isEditable && edit.canCut ? 1 : 0) |
    (!password && edit.canCopy ? 2 : 0) | (params.isEditable && edit.canPaste ? 4 : 0) |
    (edit.canSelectAll ? 8 : 0) | (history.canGoBack() ? 16 : 0) | (history.canGoForward() ? 32 : 0) |
    (selection ? 64 : 0)
  const id = ++menuId
  const timer = setTimeout(() => dismissMenu(tab), 15000).unref()
  state.menu = { id, flags, selection, frame, url: press.url, frameURL: frame.url, timer, at: performance.now() }
  state.send('CONTEXT', [tab.id, id, params.x, params.y, flags, link].join(' '))
}

function editMenu(tab, id, action) {
  const { wc, features: state } = tab
  const menu = state.menu
  if (!menu || String(menu.id) !== id) return
  dismissMenu(tab)
  if (tab !== selected || tab.pip || !focused || !visible || performance.now() - menu.at > 15000 ||
      wc.isDestroyed() || wc.getURL() !== menu.url || menu.frame.isDestroyed() || menu.frame.detached ||
      menu.frame.url !== menu.frameURL || wc.focusedFrame !== menu.frame) return
  // Only explicit, one-use menu choices can call the focused renderer's editing commands.
  switch (action) {
    case 'cut': if (menu.flags & 1) wc.cut(); break
    case 'copy': if (menu.flags & 2) wc.copy(); break
    case 'paste': if (menu.flags & 4) wc.paste(); break
    case 'selectAll': if (menu.flags & 8) wc.selectAll(); break
    case 'search':
      if (menu.flags & 64) state.openTab('https://www.bing.com/search?' + new URLSearchParams({ q: menu.selection }))
      break
  }
}

function percentage(wc) {
  return Math.round(wc.getZoomFactor() * 100)
}

function reportZoom(tab) {
  tab.features.send('ZOOM', tab.id + ' ' + percentage(tab.wc))
}

function zoom(tab, direction) {
  const { wc } = tab
  const value = percentage(wc)
  let next = 100
  if (direction > 0) next = levels.find(x => x > value) || 500
  if (direction < 0) next = levels.findLast(x => x < value) || 25
  wc.setZoomFactor(next / 100)
  reportZoom(tab)
}

function resetFind(tab) {
  const state = tab.features
  if (state.query && !tab.wc.isDestroyed()) tab.wc.stopFindInPage('clearSelection')
  state.query = ''
  state.request = null
  if (selected === tab) state.send('FOUND', tab.id + ' 0 0')
}

function find(tab, encoded, forward) {
  if (!encoded || encoded.length > 2048) return resetFind(tab)
  const query = Buffer.from(encoded, 'base64').toString('utf8')
  if (!query || query.length > 512 || query.includes('\0')) return resetFind(tab)
  const state = tab.features
  // Electron's findNext starts a new session when true and continues it when false.
  state.request = tab.wc.findInPage(query, { forward, findNext: state.query !== query })
  state.query = query
}

// Runs in a sandboxed isolated world. No web-provided code or URLs are interpolated.
async function siteIcon() {
  if (location.protocol !== 'https:' && location.protocol !== 'http:') return
  const limit = 128 * 1024
  let target
  const links = document.getElementsByTagName('link')
  for (let i = 0; i < Math.min(links.length, 256); i++) {
    const link = links[i]
    if (!link.matches('link[rel~="icon" i]') || !link.getAttribute('href')?.trim() ||
        link.href.length > 180000 || link.type === 'image/svg+xml') continue
    try {
      const url = new URL(link.href)
      const inline = /^data:image\/(png|x-icon|vnd\.microsoft\.icon);base64,/i.test(url.href)
      if (inline || (url.origin === location.origin && url.protocol === location.protocol &&
          !url.username && !url.password && url.href.length <= 4096 && !/\.svg$/i.test(url.pathname))) {
        target = url
        break
      }
    } catch { /* Ignore malformed link elements. */ }
  }
  if (!target) return
  const response = await fetch(target, {
    credentials: 'omit', redirect: 'error', referrerPolicy: 'no-referrer', mode: 'same-origin',
    signal: AbortSignal.timeout(3500), cache: 'force-cache'
  })
  if (!response.ok || !response.body) return
  const reader = response.body.getReader()
  const bytes = new Uint8Array(limit)
  let n = 0
  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    if (n + value.length > limit) return reader.cancel()
    bytes.set(value, n)
    n += value.length
  }
  // Accept only bounded raster icons. Keep image parsing in Chromium, away from the JVM.
  const header = new DataView(bytes.buffer)
  const png = n >= 24 && header.getUint32(0) === 0x89504e47 && header.getUint32(4) === 0x0d0a1a0a &&
    header.getUint32(16) <= 1024 && header.getUint32(20) <= 1024
  const ico = n >= 22 && header.getUint32(0) === 0x00000100 && header.getUint16(4, true) <= 32
  if (!png && !ico) return
  const bitmap = await createImageBitmap(new Blob([bytes.subarray(0, n)]), {
    resizeWidth: 32, resizeHeight: 32, resizeQuality: 'high'
  })
  try {
    const canvas = new OffscreenCanvas(32, 32)
    const ctx = canvas.getContext('2d')
    ctx.drawImage(bitmap, 0, 0)
    return btoa(String.fromCharCode(...ctx.getImageData(0, 0, 32, 32).data))
  } finally { bitmap.close() }
}

const iconScript = [{ code: '(' + siteIcon.toString() + ')()' }]

function attach(tab, send, openTab) {
  const { wc, id } = tab
  const state = tab.features = { send, openTab, query: '', request: null }
  wc.on('context-menu', (_, params) => showMenu(tab, params))
  wc.on('did-start-navigation', event => {
    if (event.isMainFrame || event.frame === state.menu?.frame) dismissMenu(tab)
  })
  wc.on('render-process-gone', () => dismissMenu(tab))
  let page
  async function icon() {
    const current = page
    if (!current || current.busy || current.done || current.attempts >= 2) return
    current.busy = true
    current.attempts++
    try {
      const pixels = await wc.executeJavaScriptInIsolatedWorld(1002, iconScript)
      if (page === current && !wc.isDestroyed() && typeof pixels === 'string' && pixels.length === 5464) {
        current.done = true
        send('ICON', id + ' ' + pixels)
      }
    } catch { /* Navigation, unsupported image, or blocked request. Keep the default icon. */ }
    finally { current.busy = false }
  }
  wc.on('did-navigate', () => {
    dismissMenu(tab)
    page = { attempts: 0 }
    send('ICON', id)
    resetFind(tab)
    if (selected === tab) reportZoom(tab)
  })
  wc.on('dom-ready', icon)
  wc.on('page-favicon-updated', icon)
  wc.on('found-in-page', (_, result) => {
    if (selected !== tab || result.requestId !== state.request || !result.finalUpdate) return
    send('FOUND', [id, result.activeMatchOrdinal, result.matches].join(' '))
  })
  wc.on('zoom-changed', (_, direction) => zoom(tab, direction === 'in' ? 1 : -1))
  wc.on('destroyed', () => {
    dismissMenu(tab)
    page = null
    if (selected === tab) selected = null
  })
}

function select(tab) {
  if (selected && selected !== tab) {
    dismissMenu(selected)
    resetFind(selected)
  }
  selected = tab
  resetFind(tab)
  reportZoom(tab)
}

function dispatch(tab, op, args) {
  switch (op) {
    case 'EDIT': editMenu(tab, args[0], args[1]); break
    case 'BUTTON':
      if (args[3] === '0') {
        dismissMenu(tab)
        if (args[2] === '1' && selected === tab && focused && visible && !tab.pip) {
          tab.features.rightPress = {
            x: Number(args[0]), y: Number(args[1]), url: tab.wc.getURL(), at: performance.now()
          }
        }
      }
      return false
    case 'FOCUS':
      focused = args[0] === '1'
      if (!focused) dismissMenu(tab)
      return false
    case 'VISIBLE':
      visible = args[0] === '1'
      if (!visible) dismissMenu(tab)
      return false
    case 'PINVIDEO': case 'RESTORE': case 'NAV': case 'BACK': case 'FORWARD': case 'RELOAD':
      dismissMenu(tab)
      return false
    case 'FIND': find(tab, args[0], args[1] !== '-1'); break
    case 'STOPFIND': resetFind(tab); break
    case 'ZOOM':
      if (['-1', '0', '1'].includes(args[0])) zoom(tab, Number(args[0]))
      break
    default: return false
  }
  return true
}

module.exports = { attach, select, dispatch }
