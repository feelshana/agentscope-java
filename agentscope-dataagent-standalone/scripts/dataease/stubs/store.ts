// Stand-in for the Pinia store: canvasStyle.ts reads the canvas and views from this object.
export const store: any = { canvasStyleData: null, dvInfo: { type: 'dashboard' }, canvasViewInfo: {}, componentData: [] }
export const dvMainStoreWithOut = () => store
export const useEmitt = () => ({ emitter: { emit: () => undefined } })
export const cos = Math.cos, sin = Math.sin
