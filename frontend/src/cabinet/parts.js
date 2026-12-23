import {
  BoxGeometry, CanvasTexture, Color, DoubleSide, BackSide, ExtrudeGeometry, Group, InstancedMesh, Mesh, MeshBasicMaterial,
  MeshStandardMaterial, Object3D, PlaneGeometry, PMREMGenerator, RepeatWrapping, Scene, Shape, SRGBColorSpace,
} from 'three'
import { BASE, ROW } from './size.js'

export const PITCH = 2.2
const WIDTH = 2.05
export const DEPTH = 1.75
const CARDS = 96
const TEXT = '"Gothic A1", sans-serif'
const CODE = '"Nanum Gothic Coding", monospace'

export const columnX = (column) => (column - 1.5) * PITCH
const rowY = (row) => BASE + (row + 0.5) * ROW

/** 모서리를 살짝 둥글린 철판 */
function slab(width, height, depth, radius = 0.012) {
  const shape = new Shape()
  const edge = 0.007
  const a = width / 2 - edge
  const b = height / 2 - edge
  shape.moveTo(-a + radius, -b)
  shape.lineTo(a - radius, -b)
  shape.quadraticCurveTo(a, -b, a, -b + radius)
  shape.lineTo(a, b - radius)
  shape.quadraticCurveTo(a, b, a - radius, b)
  shape.lineTo(-a + radius, b)
  shape.quadraticCurveTo(-a, b, -a, b - radius)
  shape.lineTo(-a, -b + radius)
  shape.quadraticCurveTo(-a, -b, -a + radius, -b)
  const geometry = new ExtrudeGeometry(shape, { depth: depth - 2 * edge, bevelThickness: edge, bevelSize: edge, bevelSegments: 2, curveSegments: 4 })
  geometry.translate(0, 0, -depth + edge)
  return geometry
}

function drawing(width, height, paint) {
  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  paint(canvas.getContext('2d'), width, height)
  return new CanvasTexture(canvas)
}

/** 창과 천장 등이 있는 방. 칠한 철판에 비칠 빛을 만든다. */
export function roomLight(renderer) {
  const scene = new Scene()
  const panel = (color, power, width, height, position, rotation) => {
    const mesh = new Mesh(new PlaneGeometry(width, height), new MeshBasicMaterial({ color: new Color(color).multiplyScalar(power), side: DoubleSide }))
    mesh.position.set(...position)
    mesh.rotation.set(...rotation)
    scene.add(mesh)
  }
  scene.add(new Mesh(new BoxGeometry(24, 12, 24), new MeshBasicMaterial({ color: '#c3c6c7', side: BackSide })))
  panel('#fdfcf8', 5, 7, 5, [-11, 2, 5], [0, Math.PI / 2, 0])
  panel('#ffffff', 3, 12, 1.2, [0, 5.8, 5], [Math.PI / 2, 0, 0])
  panel('#5e5f5a', 1, 24, 24, [0, -5.9, 0], [Math.PI / 2, 0, 0])
  const generator = new PMREMGenerator(renderer)
  const target = generator.fromScene(scene, 0.03)
  generator.dispose()
  scene.traverse((each) => { each.geometry?.dispose(); each.material?.dispose() })
  return target
}

/** 장면 하나에서 함께 쓰는 재질과, 그것으로 부품을 만드는 함수 */
export function createParts(envMap) {
  const grain = drawing(256, 256, (context, width, height) => {
    const image = context.createImageData(width, height)
    for (let i = 0; i < image.data.length; i += 4) {
      image.data.fill(110 + Math.random() * 60, i, i + 3)
      image.data[i + 3] = 255
    }
    context.putImageData(image, 0, 0)
  })
  grain.wrapS = grain.wrapT = RepeatWrapping
  grain.repeat.set(3, 3)
  const material = (color, roughness, light, more) => new MeshStandardMaterial({ color, roughness, envMap, envMapIntensity: light, ...more })
  const painted = (color) => material(color, 0.48, 0.62, { metalness: 0.08, bumpMap: grain, bumpScale: 0.35 })
  const body = painted('#7d8a80')
  const front = painted('#8c998e')
  const dark = material('#343a36', 0.9, 0.45)
  const metal = material('#c4c6c4', 0.3, 1, { metalness: 0.9 })
  const inner = material('#a5aaa5', 0.6, 0.5, { metalness: 0.3 })
  const card = material('#ffffff', 0.95, 0.5)

  function put(parent, geometry, look, position, cast = true) {
    const mesh = new Mesh(geometry, look)
    mesh.position.set(...position)
    mesh.castShadow = cast
    mesh.receiveShadow = true
    parent.add(mesh)
    return mesh
  }

  function paper(width, height, paint, color = '#f7f6f0') {
    const map = drawing(Math.round(width * 420), Math.round(height * 420), (context, w, h) => {
      context.fillStyle = color
      context.fillRect(0, 0, w, h)
      paint(context, w, h)
    })
    map.colorSpace = SRGBColorSpace
    map.anisotropy = 16
    const mesh = new Mesh(new PlaneGeometry(width, height), material('#ffffff', 0.95, 0.55, { map }))
    mesh.receiveShadow = true
    return mesh
  }

  function label(name, columns) {
    return paper(1.24, 0.27, (context, width, height) => {
      context.fillStyle = '#1b1d1c'
      context.textBaseline = 'middle'
      const line = (text, weight, size, y) => {
        for (; size > 20; size--) {
          context.font = `${weight} ${size}px ${CODE}`
          if (context.measureText(text).width <= width - 30) break
        }
        context.fillText(text, 15, height * y, width - 30)
      }
      line(name, 700, 40, 0.34)
      line(columns.join(', '), 400, 32, 0.73)
    })
  }

  function room() {
    const group = new Group()
    const wall = material('#dfe1df', 1, 0.72)
    const floor = material('#aeb1af', 0.8, 0.6)
    const board = material('#8d908a', 0.8, 0.4)
    put(group, new PlaneGeometry(60, 30), wall, [0, 15, -DEPTH - 0.12], false)
    put(group, new PlaneGeometry(60, 30), floor, [0, 0, 10], false).rotation.x = -Math.PI / 2
    put(group, new BoxGeometry(60, 0.11, 0.03), board, [0, 0.055, -DEPTH - 0.1])
    return { group, walls: [wall, floor, board] }
  }

  function drawer({ name, columns }, seed) {
    const group = new Group()
    put(group, slab(WIDTH - 0.078, ROW - 0.034, 0.035), front, [0, 0, 0.004])
    const tag = label(name, columns)
    tag.position.set(-0.27, 0.015, 0.013)
    group.add(tag)
    for (const [w, h, x, y] of [[1.3, 0.022, -0.27, 0.158], [1.3, 0.022, -0.27, -0.128], [0.022, 0.3, -0.91, 0.015], [0.022, 0.3, 0.37, 0.015]]) {
      put(group, new BoxGeometry(w, h, 0.022), metal, [x, y, 0.016])
    }
    put(group, new BoxGeometry(0.34, 0.03, 0.022), metal, [0.7, -0.01, 0.085])
    put(group, new BoxGeometry(WIDTH - 0.16, 0.015, DEPTH - 0.1), inner, [0, -0.22, -DEPTH / 2])
    put(group, new BoxGeometry(WIDTH - 0.16, 0.3, 0.015), inner, [0, -0.08, -DEPTH + 0.06])
    for (const side of [-1, 1]) {
      put(group, new BoxGeometry(0.022, 0.03, 0.085), metal, [0.7 + side * 0.159, -0.01, 0.045])
      put(group, new BoxGeometry(0.015, 0.3, DEPTH - 0.1), inner, [side * (WIDTH / 2 - 0.085), -0.08, -DEPTH / 2])
    }
    group.add(cards(seed))
    return group
  }

  /** 서랍에 꽂힌 색인 카드. 16장마다 색지가 하나씩 있다. */
  function cards(seed) {
    const mesh = new InstancedMesh(new BoxGeometry(WIDTH - 0.24, 0.36, 0.009), card, CARDS)
    const place = new Object3D()
    mesh.castShadow = mesh.receiveShadow = true
    for (let i = 0; i < CARDS; i++) {
      const jitter = (Math.sin(i * 12.98 + seed) * 43758.5) % 1
      place.position.set(jitter * 0.008, -0.03 + Math.abs(jitter) * 0.014, -0.07 - i * 0.0162)
      place.rotation.x = -0.16 + jitter * 0.035
      place.updateMatrix()
      mesh.setMatrixAt(i, place.matrix)
      mesh.setColorAt(i, new Color(i % 16 === 0 ? '#9fb0ba' : Math.abs(jitter) > 0.6 ? '#e9e5d8' : '#f3f1e9'))
    }
    return mesh
  }

  /** 테이블 하나의 캐비닛. 서랍마다 움직일 묶음을 함께 돌려준다. */
  function cabinet({ drawers }, column) {
    const group = new Group()
    const height = drawers.length * ROW
    group.position.x = columnX(column)
    put(group, new BoxGeometry(WIDTH - 0.08, BASE, DEPTH - 0.1), dark, [0, BASE / 2, -DEPTH / 2 - 0.05])
    put(group, slab(WIDTH, 0.045, DEPTH + 0.02), body, [0, BASE + height + 0.022, 0.01])
    put(group, new BoxGeometry(WIDTH, 0.02, DEPTH), body, [0, BASE, -DEPTH / 2])
    put(group, new BoxGeometry(WIDTH, height, 0.02), dark, [0, BASE + height / 2, -DEPTH])
    for (const side of [-1, 1]) put(group, new BoxGeometry(0.03, height, DEPTH), body, [side * (WIDTH / 2 - 0.015), BASE + height / 2, -DEPTH / 2])
    return {
      group,
      drawers: drawers.map((each, row) => {
        if (row > 0) put(group, new BoxGeometry(WIDTH - 0.06, 0.018, DEPTH - 0.02), body, [0, BASE + row * ROW, -DEPTH / 2 - 0.012])
        const moving = drawer(each, row * 7 + column)
        moving.position.y = rowY(row)
        group.add(moving)
        return moving
      }),
    }
  }

  /** 진단 번호표. 같은 서랍에 여럿이면 나란히 붙인다. */
  function ticket(text, urgent, order) {
    const mesh = paper(0.19, 0.19, (context, width, height) => {
      context.fillStyle = urgent ? '#ffffff' : '#1b1d1c'
      context.font = `700 ${String(text).length > 2 ? 40 : 56}px ${TEXT}`
      context.textAlign = 'center'
      context.textBaseline = 'middle'
      context.fillText(text, width / 2, height / 2 + 3)
    }, urgent ? '#b0211a' : '#f7f6f0')
    mesh.position.set(0.78 - order * 0.22, 0.16, 0.03)
    return mesh
  }

  /** 지금 읽는 자리를 나타내는 빨간 판 */
  function needle() {
    const mesh = put(new Group(), new BoxGeometry(WIDTH - 0.2, 0.5, 0.014), material('#b0211a', 0.7, 0.5), [0, 0.02, 0])
    mesh.visible = false
    return mesh
  }

  return { room, cabinet, ticket, needle }
}
