import cytoscape, { type Core, type ElementDefinition, type StylesheetJson } from 'cytoscape'
import fcose from 'cytoscape-fcose'
import { forwardRef, useEffect, useImperativeHandle, useRef } from 'react'
import type { DrawGraph } from './graphModel'
import type { GraphCanvasHandle, GraphCanvasProps } from './canvasTypes'

let registered = false
function register() {
  if (!registered) {
    cytoscape.use(fcose as unknown as cytoscape.Ext)
    registered = true
  }
}

/** Beyond this many edges the drawing hides edges while the reader pans or zooms and keeps a texture of the picture. */
const LARGE_EDGES = 1200
/** Beyond this many nodes the force layout runs in its draft quality. */
const LARGE_NODES = 600

function styleSheet(dark: boolean): StylesheetJson {
  const text = dark ? '#e9ecef' : '#212529'
  const outline = dark ? '#1a1b1e' : '#ffffff'
  return [
    {
      selector: 'node',
      style: {
        'background-color': 'data(color)',
        width: 'data(size)',
        height: 'data(size)',
        shape: 'data(shape)' as never,
        label: 'data(label)',
        color: text,
        'font-size': 11,
        'text-valign': 'bottom',
        'text-margin-y': 3,
        'text-wrap': 'ellipsis',
        'text-max-width': '120px',
        'text-outline-color': outline,
        'text-outline-width': 2,
        // titles appear when zoomed in (or hovered, selected, a centre); at the whole-graph zoom they would overlap
        'min-zoomed-font-size': 12,
        'border-width': 'data(borderWidth)',
        'border-color': 'data(borderColor)',
        'border-style': 'data(borderStyle)' as never,
      },
    },
    {
      selector: 'edge',
      style: {
        width: 'data(width)',
        'line-color': 'data(color)',
        'line-opacity': 'data(opacity)' as never,
        'line-style': 'data(lineStyle)' as never,
        'curve-style': 'bezier',
        'control-point-step-size': 36,
        'target-arrow-shape': 'data(arrow)' as never,
        'target-arrow-color': 'data(color)',
        'source-arrow-shape': 'data(sourceArrow)' as never,
        'source-arrow-color': 'data(color)',
        'arrow-scale': 1,
        label: 'data(label)',
        'font-size': 10,
        color: text,
        'text-background-color': outline,
        'text-background-opacity': 0.85,
        'text-background-padding': '2px',
        'min-zoomed-font-size': 8,
      },
    },
    { selector: 'node.selected, node.hover, node.centre', style: { 'min-zoomed-font-size': 0 } },
    { selector: 'node.selected', style: { 'border-width': 4, 'border-color': '#fa5252', 'border-style': 'solid', 'z-index': 10 } },
    { selector: 'node.hover', style: { 'border-width': 3, 'border-color': '#fa5252', 'z-index': 9 } },
    { selector: 'node.centre', style: { 'font-weight': 'bold', 'font-size': 13 } },
    { selector: 'node.dim', style: { opacity: 0.25 } },
    { selector: 'edge.dim', style: { 'line-opacity': 0.06 as never } },
    { selector: 'edge.selected', style: { 'line-color': '#fa5252', 'target-arrow-color': '#fa5252', 'source-arrow-color': '#fa5252', 'line-opacity': 1 as never, 'z-index': 10 } },
  ] as StylesheetJson
}

function elementsOf(graph: DrawGraph): ElementDefinition[] {
  const nodes: ElementDefinition[] = graph.nodes.map((n) => ({
    group: 'nodes',
    data: { id: n.id, label: n.label, size: n.size, color: n.color, borderColor: n.borderColor, borderStyle: n.borderStyle, borderWidth: n.borderWidth, shape: n.shape },
    position: n.position ? { ...n.position } : undefined,
    classes: n.classes.join(' '),
  }))
  const edges: ElementDefinition[] = graph.edges.map((e) => ({
    group: 'edges',
    data: {
      id: e.id,
      source: e.source,
      target: e.target,
      kind: e.kind,
      width: e.width,
      opacity: e.opacity,
      color: e.color,
      lineStyle: e.lineStyle,
      arrow: e.arrow,
      sourceArrow: e.sourceArrow,
      label: e.label,
    },
  }))
  return [...nodes, ...edges]
}

/**
 * The drawing of a graph (Cytoscape.js). It is the only module of the application that imports the library, and it is
 * loaded on demand by the graph screens. The parent owns the data (`graph`) and the selection; the canvas reports clicks and
 * hovers. A change of `graph` adds, removes and updates elements by id, so what is already drawn keeps its place; `layoutKey`
 * says when the layout runs again (`force`: fcose from the current positions; `preset`: the positions of the nodes).
 */
export const GraphCanvas = forwardRef<GraphCanvasHandle, GraphCanvasProps>(function GraphCanvas(
  { graph, layout, layoutKey, selectedId, selectedEdgeId, dark, label, onSelectNode, onSelectEdge, onHover, onReady },
  ref,
) {
  const container = useRef<HTMLDivElement>(null)
  const cyRef = useRef<Core | null>(null)
  const callbacks = useRef({ onSelectNode, onSelectEdge, onHover })
  callbacks.current = { onSelectNode, onSelectEdge, onHover }
  const lastLayoutKey = useRef<string | null>(null)
  /** The nodes the last layout placed: a change of this set lays the graph out again, whatever `layoutKey` says. */
  const lastNodeSet = useRef<string>('')
  const running = useRef<{ stop(): unknown } | null>(null)
  const graphRef = useRef(graph)
  graphRef.current = graph

  /** Records on the container what is drawn and how long the layout took (the specs and the measurements read it). */
  function mark(cy: Core, started: number) {
    const element = container.current
    if (!element) return
    element.dataset.layoutMs = String(Math.round(performance.now() - started))
    element.dataset.nodes = String(cy.nodes().length)
    element.dataset.edges = String(cy.edges().length)
    element.dataset.ready = 'true'
    element.dataset.stacked = String(stackedNodes(cy))
  }

  function runLayout(cy: Core, first: boolean) {
    const nodes = cy.nodes().length
    if (nodes === 0) return
    const started = performance.now()
    // a layout still running (rapid toggles) is stopped before the next one starts
    running.current?.stop()
    if (container.current) container.current.dataset.ready = 'false'
    if (layout === 'preset') {
      const preset = cy.layout({ name: 'preset', fit: true, padding: 40 })
      preset.one('layoutstop', () => mark(cy, started))
      running.current = preset
      preset.run()
      return
    }
    const draft = nodes > LARGE_NODES
    const force = cy.layout({
      name: 'fcose',
      quality: draft ? 'draft' : 'default',
      // a large graph is placed from scratch: starting from the earlier positions (incremental) costs many times as much
      randomize: first || draft,
      animate: !first && nodes <= 400,
      animationDuration: 350,
      fit: true,
      padding: 40,
      nodeSeparation: 90,
      nodeRepulsion: () => 6500,
      idealEdgeLength: () => 90,
      edgeElasticity: () => 0.4,
      numIter: draft ? 1200 : 2500,
    } as cytoscape.LayoutOptions)
    force.one('layoutstop', () => mark(cy, started))
    running.current = force
    force.run()
  }

  // create and destroy the instance
  useEffect(() => {
    register()
    const element = container.current
    if (!element) return
    const cy = cytoscape({
      container: element,
      elements: [],
      style: styleSheet(dark),
      minZoom: 0.05,
      maxZoom: 4,
      wheelSensitivity: 0.25,
      boxSelectionEnabled: false,
      autounselectify: true,
    })
    cyRef.current = cy
    cy.on('tap', 'node', (event) => callbacks.current.onSelectNode(event.target.id() as string))
    cy.on('tap', 'edge', (event) => callbacks.current.onSelectEdge?.(event.target.id() as string))
    cy.on('tap', (event) => {
      if (event.target === cy) callbacks.current.onSelectNode(null)
    })
    cy.on('mouseover', 'node', (event) => {
      const node = event.target
      node.addClass('hover')
      const position = node.renderedPosition()
      callbacks.current.onHover({ id: node.id() as string, x: position.x, y: position.y })
    })
    cy.on('mouseout', 'node', (event) => {
      event.target.removeClass('hover')
      callbacks.current.onHover(null)
    })
    cy.on('pan zoom', () => callbacks.current.onHover(null))
    onReady?.(cy)
    return () => {
      running.current?.stop()
      cy.destroy()
      cyRef.current = null
      lastLayoutKey.current = null
      lastNodeSet.current = ''
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- the instance is created once; props are applied by the effects below
  }, [])

  // elements: add, remove, update by id, then lay out when the key changed
  useEffect(() => {
    const cy = cyRef.current
    if (!cy) return
    const large = graph.edges.length > LARGE_EDGES
    const wanted = elementsOf(graph)
    const wantedIds = new Set(wanted.map((e) => e.data.id as string))
    cy.batch(() => {
      cy.elements().filter((el) => !wantedIds.has(el.id())).remove()
      const fresh: ElementDefinition[] = []
      const placed = cy.nodes().length > 0
      for (const def of wanted) {
        const existing = cy.getElementById(def.data.id as string)
        if (existing.empty()) {
          // a node added to a drawn graph starts next to a node it is linked to, so the layout moves it from there
          if (placed && def.group === 'nodes' && !def.position) def.position = startPosition(cy, graph, def.data.id as string)
          fresh.push(def)
        } else {
          existing.data(def.data)
          existing.classes(def.classes ?? '')
          if (def.position && existing.isNode()) existing.position(def.position)
        }
      }
      if (fresh.length > 0) cy.add(fresh)
    })
    const opts = cy as unknown as { renderer(): { hideEdgesOnViewport: boolean; textureOnViewport: boolean } }
    try {
      opts.renderer().hideEdgesOnViewport = large
      opts.renderer().textureOnViewport = large
    } catch {
      // headless instances have no renderer
    }
    const nodeSet = graph.nodes.map((n) => n.id).join('|')
    if (lastLayoutKey.current !== layoutKey || lastNodeSet.current !== nodeSet) {
      const first = lastLayoutKey.current === null
      lastLayoutKey.current = layoutKey
      lastNodeSet.current = nodeSet
      runLayout(cy, first)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- runLayout reads `layout`, which is part of layoutKey
  }, [graph, layoutKey])

  // the selection
  useEffect(() => {
    const cy = cyRef.current
    if (!cy) return
    cy.batch(() => {
      cy.elements().removeClass('selected dim')
      if (selectedId) {
        const node = cy.getElementById(selectedId)
        if (node.nonempty()) {
          node.addClass('selected')
          if (graphRef.current.edges.length <= LARGE_EDGES) {
            const around = node.closedNeighborhood()
            cy.elements().not(around).addClass('dim')
          }
        }
      }
      if (selectedEdgeId) cy.getElementById(selectedEdgeId).addClass('selected')
    })
  }, [selectedId, selectedEdgeId, graph])

  // the colour scheme
  useEffect(() => {
    cyRef.current?.style(styleSheet(dark))
  }, [dark])

  // keep the drawing sized to its container
  useEffect(() => {
    const element = container.current
    if (!element || typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(() => cyRef.current?.resize())
    observer.observe(element)
    return () => observer.disconnect()
  }, [])

  useImperativeHandle(
    ref,
    () => ({
      zoomIn: () => zoomBy(cyRef.current, 1.3),
      zoomOut: () => zoomBy(cyRef.current, 1 / 1.3),
      fit: () => cyRef.current?.fit(undefined, 40),
      reset: () => {
        const cy = cyRef.current
        if (!cy) return
        runLayout(cy, true)
      },
      focus: (id: string) => {
        const cy = cyRef.current
        const node = cy?.getElementById(id)
        if (cy && node && node.nonempty()) {
          cy.animate({ center: { eles: node }, zoom: Math.max(cy.zoom(), 1.2) }, { duration: 250 })
        }
      },
      stats: () => {
        const cy = cyRef.current
        return { nodes: cy?.nodes().length ?? 0, edges: cy?.edges().length ?? 0 }
      },
      cy: () => cyRef.current,
    }),
    // eslint-disable-next-line react-hooks/exhaustive-deps -- runLayout is recreated every render but reads only props that the handle needs fresh
    [layout],
  )

  // not a tab stop: the drawing has no keyboard action, the Table tab of each screen is the keyboard alternative
  return <div ref={container} role="img" aria-label={label} data-testid="graph-canvas" style={{ width: '100%', height: '100%' }} />
})

/** Where a new node starts: beside the first drawn node it is linked to, otherwise the middle of the drawing. */
function startPosition(cy: Core, graph: DrawGraph, id: string): { x: number; y: number } {
  const jitter = () => (Math.random() - 0.5) * 60
  for (const edge of graph.edges) {
    const other = edge.source === id ? edge.target : edge.target === id ? edge.source : null
    const node = other ? cy.getElementById(other) : null
    if (node && node.nonempty()) {
      const p = node.position()
      return { x: p.x + jitter(), y: p.y + jitter() }
    }
  }
  const extent = cy.extent()
  return { x: (extent.x1 + extent.x2) / 2 + jitter(), y: (extent.y1 + extent.y2) / 2 + jitter() }
}

/** How many nodes sit on the same spot as another one (a layout that did not run leaves them stacked). */
function stackedNodes(cy: Core): number {
  const seen = new Map<string, number>()
  cy.nodes().forEach((node) => {
    const p = node.position()
    const key = `${Math.round(p.x)}:${Math.round(p.y)}`
    seen.set(key, (seen.get(key) ?? 0) + 1)
  })
  let stacked = 0
  seen.forEach((count) => {
    if (count > 1) stacked += count
  })
  return stacked
}

function zoomBy(cy: Core | null, factor: number) {
  if (!cy) return
  cy.zoom({ level: cy.zoom() * factor, renderedPosition: { x: cy.width() / 2, y: cy.height() / 2 } })
}

export default GraphCanvas
