import { DirectionalLight, NoToneMapping, PCFShadowMap, PerspectiveCamera, Raycaster, Scene, Vector2, WebGLRenderer } from 'three'
import { columnX, createParts, PITCH, roomLight } from './parts.js'
import { cabinetHeight } from './size.js'

const CAMERA_HEIGHT = 3.1
const DISTANCE = 15
const LIGHT = { wall: 1, env: 1.18, sun: 2.3 }
const DARK = { wall: 0.16, env: 0.5, sun: 0.9 }

/**
 * 캐비닛 장면. 움직이는 것이 있을 때만 그린다.
 * view: { open: 서랍 → 열 깊이, focus: 가운데 둘 테이블 번호, close: 한 캐비닛을 비스듬히 볼지, inserted: 새로 끼울 서랍, reading: 읽는 중인 서랍, still, dark }
 */
export function createScene(canvas, cabinets, tickets) {
  const renderer = new WebGLRenderer({ canvas, antialias: true })
  renderer.toneMapping = NoToneMapping
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = PCFShadowMap
  renderer.shadowMap.autoUpdate = false
  const scene = new Scene()
  const camera = new PerspectiveCamera(16, 1, 0.1, 80)
  const light = roomLight(renderer)
  const parts = createParts(light.texture)

  const sun = new DirectionalLight('#fffdf9', LIGHT.sun)
  sun.position.set(-5, 8.5, 7)
  sun.castShadow = true
  sun.shadow.mapSize.set(2048, 2048)
  Object.assign(sun.shadow.camera, { left: -7, right: 7, top: 6, bottom: -4, far: 24 })
  Object.assign(sun.shadow, { radius: 5, bias: -0.0003, normalBias: 0.012 })
  scene.add(sun)

  const room = parts.room()
  scene.add(room.group)
  const drawers = new Map()
  cabinets.forEach((cabinet, column) => {
    const built = parts.cabinet(cabinet, column)
    scene.add(built.group)
    built.drawers.forEach((group, row) => {
      const drawer = { ...cabinet.drawers[row], group, cabinet: built.group, y: group.position.y, z: 0 }
      group.traverse((each) => { each.userData.drawer = drawer })
      drawers.set(drawer.key, drawer)
    })
  })
  const counts = {}
  for (const { key, text, urgent } of tickets) {
    const drawer = drawers.get(key)
    if (!drawer) continue
    counts[key] = (counts[key] ?? -1) + 1
    if (counts[key] > 7) continue
    const mesh = parts.ticket(text, urgent, counts[key])
    mesh.userData.drawer = drawer
    // 사라진 인덱스는 서랍이 없으므로 빈 자리에 붙인다
    if (drawer.gone) {
      mesh.position.add(drawer.group.position)
      drawer.cabinet.add(mesh)
    } else drawer.group.add(mesh)
  }
  const needle = parts.needle()

  const looks = new Set()
  scene.traverse(({ material }) => material && looks.add(material))
  looks.add(needle.material)
  for (const look of looks) look.userData = { env: look.envMapIntensity, color: look.color.clone() }

  const materials = [...looks]
  let view = { open: {}, focus: 0 }
  let hot = null
  let focus = null
  let dark = null
  let request = 0
  let last = 0
  let sweep = 0

  function tint() {
    if (dark === Boolean(view.dark)) return
    dark = Boolean(view.dark)
    const level = dark ? DARK : LIGHT
    sun.intensity = level.sun
    for (const look of materials) {
      look.envMapIntensity = look.userData.env * level.env
      look.color.copy(look.userData.color).multiplyScalar(room.walls.includes(look) ? level.wall : 1)
    }
  }

  /** 서랍을 목표 자리로 옮긴다. 아직 움직이는 중이면 true */
  function move(elapsed) {
    const step = view.still ? 1 : 1 - Math.exp(-elapsed / 150)
    let moving = false
    for (const drawer of drawers.values()) {
      const arriving = drawer.key === view.inserted
      drawer.group.visible = !drawer.gone || arriving
      if (drawer.gone && !arriving) {
        // 다음에 들어올 때 캐비닛 앞에서 시작한다
        drawer.z = 2.6
        continue
      }
      const target = Math.max(view.open[drawer.key] ?? 0, drawer === hot && !view.close ? 0.4 : 0)
      const slow = drawer.gone && drawer.z > target + 0.02 ? step * 0.35 : step
      drawer.z += (target - drawer.z) * slow
      if (Math.abs(target - drawer.z) < 0.001) drawer.z = target
      else moving = true
      drawer.group.position.z = drawer.z
    }
    if (focus !== null && Math.abs(view.focus - focus) > 0.001) {
      focus += (view.focus - focus) * step
      moving = true
    } else focus = view.focus
    const read = !view.still && drawers.get(view.reading)
    needle.visible = Boolean(read)
    if (read) {
      sweep = (sweep + elapsed / 2400) % 1
      if (needle.parent !== read.group) read.group.add(needle)
      needle.position.z = -0.08 - sweep * 1.52
      moving = true
    }
    return moving
  }

  function aim(width, height) {
    camera.aspect = width / height
    const wide = view.columnsWidth > 0
    if (view.close) {
      const x = columnX(focus)
      const tall = cabinetHeight(cabinets[view.focus]?.drawers.length ?? 1)
      const far = Math.max(1, tall / 2.4) * (wide ? 1 : 1.06) * Math.max(1, 1.15 / camera.aspect)
      camera.fov = 24
      camera.clearViewOffset()
      camera.position.set(x - 3.5 * far, 3.7 * far, 6.7 * far)
      camera.lookAt(x - 0.02, Math.max(0.92, tall * 0.4), 0.35)
    } else {
      // 건축 사진처럼 수직선을 세운 채 위에서 내려다본다. 캐비닛 폭이 아래 목록의 칸과 맞는다
      const unit = wide ? view.columnsWidth / 4 / PITCH : width / (PITCH * 1.72)
      camera.fov = (2 * Math.atan(height / 2 / unit / DISTANCE) * 180) / Math.PI
      camera.position.set(wide ? 0 : columnX(focus), CAMERA_HEIGHT, DISTANCE)
      camera.rotation.set(0, 0, 0)
      camera.setViewOffset(width, height, 0, CAMERA_HEIGHT * unit - height / 2 + 26, width, height)
    }
    camera.updateProjectionMatrix()
  }

  function draw(now) {
    request = 0
    const width = canvas.clientWidth
    const height = canvas.clientHeight
    if (!width || !height) return
    const moving = move(Math.min(50, now - last))
    last = now
    tint()
    aim(width, height)
    renderer.shadowMap.needsUpdate = true
    renderer.render(scene, camera)
    if (moving) invalidate()
  }

  function invalidate() {
    if (request) return
    request = requestAnimationFrame(draw)
  }

  const ray = new Raycaster()
  const point = new Vector2()

  return {
    update(next) {
      view = { ...view, ...next }
      last = performance.now()
      invalidate()
    },
    resize(columnsWidth) {
      renderer.setPixelRatio(Math.min(2, window.devicePixelRatio))
      renderer.setSize(canvas.clientWidth, canvas.clientHeight, false)
      this.update({ columnsWidth })
    },
    /** 화면 좌표에 있는 서랍. 없으면 null */
    at(clientX, clientY) {
      const box = canvas.getBoundingClientRect()
      point.set(((clientX - box.left) / box.width) * 2 - 1, 1 - ((clientY - box.top) / box.height) * 2)
      ray.setFromCamera(point, camera)
      const hits = ray.intersectObjects([...drawers.values()].filter(({ group }) => group.visible).map(({ group }) => group), true)
      return hits[0]?.object.userData.drawer ?? null
    },
    hover(drawer) {
      if (hot === drawer) return
      hot = drawer
      last = performance.now()
      invalidate()
    },
    dispose() {
      cancelAnimationFrame(request)
      scene.traverse((each) => {
        each.geometry?.dispose()
        each.dispose?.()
      })
      for (const look of materials) {
        look.map?.dispose()
        look.bumpMap?.dispose()
        look.dispose()
      }
      light.dispose()
      renderer.dispose()
    },
  }
}
