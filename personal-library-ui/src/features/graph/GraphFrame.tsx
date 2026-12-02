import { Box, Button, Center, Group, Loader, Paper, Text, useComputedColorScheme } from '@mantine/core'
import { lazy, Suspense, useRef, useState, type ReactNode } from 'react'
import type { GraphCanvasHandle, HoverInfo } from './canvasTypes'
import type { DrawGraph } from './graphModel'

/** The drawing library is loaded the first time a graph screen is shown, never with the rest of the application. */
const GraphCanvas = lazy(() => import('./GraphCanvas'))

export interface GraphFrameProps {
  graph: DrawGraph
  layout: 'force' | 'preset'
  layoutKey: string
  selectedId: string | null
  selectedEdgeId?: string | null
  /** Accessible name of the drawing. */
  label: string
  height: number | string
  onSelectNode: (id: string | null) => void
  onSelectEdge?: (id: string) => void
  /** What the tooltip of the hovered node says; null draws none. */
  tooltip?: (id: string) => ReactNode
  /** Called with the handle once the drawing exists (zoom, fit, focus). */
  handleRef?: { current: GraphCanvasHandle | null }
}

/** The drawing with its zoom, fit and reset buttons and the hover tooltip. */
export function GraphFrame(props: GraphFrameProps) {
  const dark = useComputedColorScheme('light') === 'dark'
  const own = useRef<GraphCanvasHandle | null>(null)
  const handle = props.handleRef ?? own
  const [hover, setHover] = useState<HoverInfo | null>(null)
  const tip = hover && props.tooltip ? props.tooltip(hover.id) : null
  return (
    <Box pos="relative" h={props.height} data-testid="graph-frame" style={{ minHeight: 280 }}>
      <Suspense
        fallback={
          <Center h="100%" data-testid="graph-loading">
            <Loader />
          </Center>
        }
      >
        <GraphCanvas
          ref={(instance) => {
            handle.current = instance
          }}
          graph={props.graph}
          layout={props.layout}
          layoutKey={props.layoutKey}
          selectedId={props.selectedId}
          selectedEdgeId={props.selectedEdgeId}
          dark={dark}
          label={props.label}
          onSelectNode={props.onSelectNode}
          onSelectEdge={props.onSelectEdge}
          onHover={setHover}
        />
      </Suspense>
      <Group gap={4} pos="absolute" top={8} right={8} role="toolbar" aria-label="Zoom">
        <Button size="compact-sm" variant="default" onClick={() => handle.current?.zoomIn()} aria-label="Zoom in" data-testid="zoom-in">
          +
        </Button>
        <Button size="compact-sm" variant="default" onClick={() => handle.current?.zoomOut()} aria-label="Zoom out" data-testid="zoom-out">
          −
        </Button>
        <Button size="compact-sm" variant="default" onClick={() => handle.current?.fit()} data-testid="zoom-fit">
          Fit
        </Button>
        <Button size="compact-sm" variant="default" onClick={() => handle.current?.reset()} data-testid="zoom-reset">
          Reset
        </Button>
      </Group>
      {tip && hover && (
        <Paper
          withBorder
          shadow="sm"
          p={6}
          pos="absolute"
          style={{ left: Math.max(4, hover.x + 14), top: Math.max(4, hover.y + 14), pointerEvents: 'none', maxWidth: 280, zIndex: 5 }}
          data-testid="graph-tooltip"
        >
          <Text size="sm">{tip}</Text>
        </Paper>
      )}
    </Box>
  )
}
