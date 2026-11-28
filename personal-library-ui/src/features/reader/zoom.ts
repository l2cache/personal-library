/** Zoom levels offered by the reader. */
export const ZOOM_STEPS = [0.5, 0.75, 1, 1.25, 1.5, 2, 3]
export const DEFAULT_ZOOM_INDEX = 2

/** CSS pixels per PDF point at 100 %: a PDF point is 1/72 inch and a CSS inch is 96 px. */
const CSS_PIXELS_PER_POINT = 96 / 72

/**
 * 100 % is actual size: the page is shown at its physical size on a 96 dpi screen (an A4 page is about 794 px wide),
 * and every other level is a multiple of that. Returns the pdf.js viewport scale (CSS pixels per PDF point).
 */
export function viewportScale(zoom: number): number {
  return zoom * CSS_PIXELS_PER_POINT
}
