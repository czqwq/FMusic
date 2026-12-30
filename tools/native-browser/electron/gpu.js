'use strict'

// Main process only. Electron keeps GPU handles local to this process.
const { app } = require('electron')
const frames = require('./frame.node')
const enabled = app.commandLine.hasSwitch('fm-gpu') && typeof frames.publishTexture === 'function'
if (enabled) app.commandLine.appendSwitch('force_high_performance_gpu')
exports.offscreen = enabled ? { useSharedTexture: true, sharedTexturePixelFormat: 'argb' } : true

let cpu = !enabled
const attached = new Map()
function fallback() {
  if (cpu) return
  cpu = true
  frames.resetTexture()
  process.stdout.write('FM GPU \n')
  for (const [wc, active] of attached) {
    if (!wc.isDestroyed() && active()) wc.invalidate()
  }
}
exports.fallback = fallback

function bitmap(image) {
  if (!image || image.isEmpty()) return false
  const { width, height } = image.getSize()
  if (width > 0 && height > 0 && width <= 1920 && height <= 1080) {
    frames.publish(width, height, image.toBitmap())
    return true
  }
  return false
}

// Document PiP's child compositing surface supports capturePage but does not
// emit the usual offscreen paint events. Drop just the current D3D surface.
// The parent publishes a fresh GPU handle when it becomes active again.
exports.pipBitmap = function (image, first) {
  if (!bitmap(image)) return false
  if (first && !cpu) {
    frames.resetTexture()
    process.stdout.write('FM GPU \n')
  }
  return true
}

exports.attach = function (wc, active = () => true) {
  attached.set(wc, active)
  let busy = false
  let dirty = false
  let delayed
  // useSharedTexture is immutable. On interop failure read back from the
  // same web contents, preserving page state instead of reopening the URL.
  async function capture() {
    if (busy) { dirty = true; return }
    if (wc.isDestroyed() || !active() || !wc.isPainting()) return
    dirty = false
    busy = true
    try {
      const image = await wc.capturePage()
      if (!wc.isDestroyed() && active() && wc.isPainting()) bitmap(image)
    } catch { /* View navigation may cancel a readback. */ }
    finally {
      busy = false
      if (dirty) setImmediate(capture)
    }
  }
  wc.once('destroyed', () => { clearTimeout(delayed); attached.delete(wc) })
  wc.on('paint', (event, dirtyRect, image) => {
    const texture = event.texture
    try {
      if (!active()) return
      if (!texture) {
        // invalidate() can emit an empty paint before the first D3D surface arrives.
        if (!image || image.isEmpty()) {
          if (!cpu && !delayed) delayed = setTimeout(() => {
            delayed = null
            if (!wc.isDestroyed() && active() && wc.isPainting()) { fallback(); capture() }
          }, 2000)
          return
        }
        fallback()
        return bitmap(image)
      }
      clearTimeout(delayed)
      delayed = null
      const info = texture.textureInfo
      if (info.widgetType === 'popup') return
      if (!cpu) {
        const handle = info.handle?.ntHandle
        const token = handle && frames.publishTexture(handle)
        if (typeof token === 'string') {
          if (token === 'retry') setTimeout(() => {
            if (!wc.isDestroyed() && active() && wc.isPainting()) wc.invalidate()
          }, 16)
          else if (token) process.stdout.write('FM GPU ' + token + '\n')
          return
        }
        fallback()
      }
      capture()
    } finally { texture?.release() }
  })
}
