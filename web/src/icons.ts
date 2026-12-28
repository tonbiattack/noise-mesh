export type IconName =
  | 'brand'
  | 'overview'
  | 'timeline'
  | 'events'
  | 'tags'
  | 'settings'
  | 'export'

/** Simple stroke-only icon paths shared by the header and tab navigation. */
export const ICON_PATHS: Record<IconName, string> = {
  brand: 'M4 15v-6M8 19V5M12 16V8M16 21V3M20 15v-6',
  overview: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z',
  timeline: 'M4 18l5-6 4 3 6-9M15 6h4v4',
  events: 'M13 2 4 14h7l-1 8 9-12h-7l1-8z',
  tags: 'M20.6 13.4l-7.2 7.2a2 2 0 0 1-2.8 0L3 13V3h10l7.6 7.6a2 2 0 0 1 0 2.8zM7 7h.01',
  settings: 'M4 6h8M16 6h4M4 12h2M10 12h10M4 18h10M18 18h2M14 4v4M8 10v4M18 16v4',
  export: 'M12 3v12M7 10l5 5 5-5M4 21h16',
}
