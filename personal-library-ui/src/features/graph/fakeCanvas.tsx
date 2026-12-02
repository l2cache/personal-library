import { forwardRef, useImperativeHandle } from 'react'
import type { GraphCanvasHandle, GraphCanvasProps } from './canvasTypes'

/**
 * A stand-in for the drawing in unit tests (jsdom has no canvas): the nodes and edges it was given as buttons, so a test can
 * click them, and the layout and selection as attributes. The real drawing is covered by the Playwright specs.
 */
const FakeCanvas = forwardRef<GraphCanvasHandle, GraphCanvasProps>(function FakeCanvas(props, ref) {
  useImperativeHandle(ref, () => ({
    zoomIn: () => undefined,
    zoomOut: () => undefined,
    fit: () => undefined,
    reset: () => undefined,
    focus: (id: string) => {
      document.body.dataset.focused = id
    },
    stats: () => ({ nodes: props.graph.nodes.length, edges: props.graph.edges.length }),
    cy: () => null,
  }))
  return (
    <div data-testid="graph-canvas" data-layout={props.layout} data-selected={props.selectedId ?? ''} aria-label={props.label}>
      {props.graph.nodes.map((node) => (
        <button
          key={node.id}
          type="button"
          data-testid="canvas-node"
          data-id={node.id}
          data-x={node.position?.x}
          data-y={node.position?.y}
          data-color={node.color}
          data-size={node.size}
          data-border={node.borderStyle}
          data-classes={node.classes.join(' ')}
          onClick={() => props.onSelectNode(node.id)}
        >
          {node.label}
        </button>
      ))}
      {props.graph.edges.map((edge) => (
        <button
          key={edge.id}
          type="button"
          data-testid="canvas-edge"
          data-id={edge.id}
          data-kind={edge.kind}
          data-source={edge.source}
          data-target={edge.target}
          data-width={edge.width}
          data-arrow={edge.arrow}
          onClick={() => props.onSelectEdge?.(edge.id)}
        >
          {edge.kind}
        </button>
      ))}
    </div>
  )
})

export default FakeCanvas
