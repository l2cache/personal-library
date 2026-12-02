import type { Core } from 'cytoscape'
import type { DrawGraph } from './graphModel'

/** What the views can ask of the drawing. */
export interface GraphCanvasHandle {
  zoomIn(): void
  zoomOut(): void
  /** Show the whole graph. */
  fit(): void
  /** Lay the graph out again from scratch and show it whole. */
  reset(): void
  /** Centre a node. */
  focus(id: string): void
  stats(): { nodes: number; edges: number }
  cy(): Core | null
}

export interface HoverInfo {
  id: string
  /** Position of the node inside the drawing, in pixels. */
  x: number
  y: number
}

export interface GraphCanvasProps {
  graph: DrawGraph
  /** `force` places the nodes; `preset` uses their `position`. */
  layout: 'force' | 'preset'
  /** The layout runs again when this changes. */
  layoutKey: string
  selectedId: string | null
  selectedEdgeId?: string | null
  dark: boolean
  /** Accessible name of the drawing; the table view is its keyboard alternative. */
  label: string
  onSelectNode: (id: string | null) => void
  onSelectEdge?: (id: string) => void
  onHover: (hover: HoverInfo | null) => void
  onReady?: (cy: Core) => void
}
