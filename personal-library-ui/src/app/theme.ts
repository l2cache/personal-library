import { createTheme } from '@mantine/core'

/**
 * Every popover (and with it every Select dropdown, which is a Popover underneath) is positioned `fixed`. An
 * absolutely positioned dropdown is part of the document: below the last element of a page it lengthens the page, and
 * with the default flip the dropdown then jumps above its target, the page shrinks, the scroll position is clamped,
 * and the dropdown jumps back below: the page blinks. A fixed dropdown never changes the height of the document.
 */
export const theme = createTheme({
  components: {
    Popover: { defaultProps: { floatingStrategy: 'fixed' } },
  },
})
