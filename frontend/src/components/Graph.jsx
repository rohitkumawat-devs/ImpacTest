import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  Background,
  BaseEdge,
  Controls,
  EdgeLabelRenderer,
  Handle,
  MarkerType,
  ReactFlow,
  ReactFlowProvider,
  getBezierPath,
  useReactFlow,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'

const COLORS = {
  changed: '#ff5248',
  affected: '#e5a94f',
  selected: '#f4f4f5',
  removed: '#ff7b72',
  unaffected: '#6e6e75',
}

const NODE_WIDTH = 252
const COL_SPACING = 408
const ROW_SPACING = 114
const NODE_HEIGHT_EST = 86

const ACTUAL_DEPENDENCY_TYPES = new Set(['IMPORT', 'REFERENCE', 'SUPERTYPE'])
const SYNTHETIC_PROPAGATION_TYPES = new Set(['SUBTYPE_PROPAGATION', 'IMPL_CONVENTION'])
const HISTORICAL_TYPES = new Set(['REMOVED_OR_RENAMED'])
const ALL_RELATIONSHIP_TYPES = new Set([
  ...ACTUAL_DEPENDENCY_TYPES,
  ...SYNTHETIC_PROPAGATION_TYPES,
  ...HISTORICAL_TYPES,
])

const EDGE_LABELS = {
  IMPORT: 'import',
  REFERENCE: 'reference',
  SUPERTYPE: 'supertype',
  SUBTYPE_PROPAGATION: 'subtype propagation (synthetic)',
  IMPL_CONVENTION: 'impl convention (synthetic)',
  REMOVED_OR_RENAMED: 'removed / renamed',
}

const EDGE_SHORT_LABELS = {
  IMPORT: 'IMPORT',
  REFERENCE: 'REFERENCE',
  SUPERTYPE: 'SUPERTYPE',
  SUBTYPE_PROPAGATION: 'SUBTYPE (SYNTHETIC)',
  IMPL_CONVENTION: '*IMPL (SYNTHETIC)',
  REMOVED_OR_RENAMED: 'REMOVED / RENAMED',
}

const KIND_META = {
  changed: {
    badge: 'Changed Class',
    accent: '#ff5248',
    bg: 'linear-gradient(180deg, rgba(255,82,72,0.10) 0%, #101011 72%)',
    border: 'rgba(255,82,72,0.72)',
    badgeBg: 'rgba(255,82,72,0.16)',
    badgeText: '#ff8a83',
    badgeBorder: 'rgba(255,82,72,0.38)',
    glow: '0 0 24px rgba(255,82,72,0.22)',
  },
  affected: {
    badge: 'Affected Class',
    accent: '#e5a94f',
    bg: 'linear-gradient(180deg, rgba(229,169,79,0.09) 0%, #101011 72%)',
    border: 'rgba(229,169,79,0.68)',
    badgeBg: 'rgba(229,169,79,0.14)',
    badgeText: '#f0c274',
    badgeBorder: 'rgba(229,169,79,0.36)',
    glow: 'none',
  },
  selected: {
    badge: 'Selected Test',
    accent: '#f4f4f5',
    bg: 'linear-gradient(180deg, rgba(255,255,255,0.07) 0%, #101011 72%)',
    border: 'rgba(244,244,245,0.78)',
    badgeBg: 'rgba(255,255,255,0.11)',
    badgeText: '#f4f4f5',
    badgeBorder: 'rgba(255,255,255,0.24)',
    glow: 'none',
  },
  removed: {
    badge: 'Removed / Renamed',
    accent: '#ff7b72',
    bg: 'linear-gradient(180deg, rgba(255,123,114,0.08) 0%, #101011 72%)',
    border: 'rgba(255,123,114,0.68)',
    badgeBg: 'rgba(255,123,114,0.14)',
    badgeText: '#ffa198',
    badgeBorder: 'rgba(255,123,114,0.36)',
    glow: 'none',
  },
  unaffected: {
    badge: 'Class',
    accent: '#6e6e75',
    bg: '#101011',
    border: '#34343a',
    badgeBg: 'rgba(255,255,255,0.05)',
    badgeText: '#99999e',
    badgeBorder: '#2a2a2f',
    glow: 'none',
  },
}

function parseIdentity(fullId) {
  const colonIdx = fullId.indexOf(':')
  const moduleName = colonIdx > 0 ? fullId.slice(0, colonIdx) : null
  const fqn = colonIdx > 0 ? fullId.slice(colonIdx + 1) : fullId
  const segments = fqn.split('.')
  if (segments.length <= 1) {
    return { moduleName, packageName: '', shortName: fqn, fqn }
  }
  // Keep nested classes like Outer.Inner attached to their short name.
  let splitAt = segments.length - 1
  while (splitAt > 0 && /^[A-Z]/.test(segments[splitAt - 1])) {
    splitAt -= 1
  }
  if (splitAt === 0) {
    return { moduleName, packageName: '', shortName: fqn, fqn }
  }
  return {
    moduleName,
    packageName: segments.slice(0, splitAt).join('.'),
    shortName: segments.slice(splitAt).join('.'),
    fqn,
  }
}

function getEdgeStyleMeta(type, targetIsChanged) {
  if (SYNTHETIC_PROPAGATION_TYPES.has(type)) {
    return {
      category: 'synthetic',
      categoryLabel: 'Synthetic propagation',
      stroke: '#7c93ff',
      strokeDasharray: '6 4',
      animated: false,
      label: EDGE_LABELS[type],
      shortLabel: EDGE_SHORT_LABELS[type],
    }
  }
  if (HISTORICAL_TYPES.has(type)) {
    return {
      category: 'historical',
      categoryLabel: 'Historical / change',
      stroke: '#ff7b72',
      strokeDasharray: '2 4',
      animated: false,
      label: EDGE_LABELS[type],
      shortLabel: EDGE_SHORT_LABELS[type],
    }
  }
  return {
    category: 'actual',
    categoryLabel: 'Actual dependency',
    stroke: targetIsChanged ? '#ff5248' : '#a1a1aa',
    strokeDasharray: undefined,
    animated: false,
    label: EDGE_LABELS[type],
    shortLabel: EDGE_SHORT_LABELS[type],
  }
}

function chooseHandles(sourcePos, targetPos) {
  if (sourcePos.x > targetPos.x) {
    return { sourceHandle: 'l-out', targetHandle: 'r-in' }
  }
  if (sourcePos.x < targetPos.x) {
    return { sourceHandle: 'r-out', targetHandle: 'l-in' }
  }
  if (sourcePos.y < targetPos.y) {
    return { sourceHandle: 'b-out', targetHandle: 't-in' }
  }
  return { sourceHandle: 't-out', targetHandle: 'b-in' }
}

// side handles link a class to its test; top and bottom handles carry the dependency chain (mock mode)
const ClassNode = ({ data }) => (
  <>
    <Handle id="top" type="target" position="top" className="!opacity-0" />
    <Handle id="left" type="target" position="left" className="!opacity-0" />
    {data.label}
    <Handle id="right" type="source" position="right" className="!opacity-0" />
    <Handle id="bottom" type="source" position="bottom" className="!opacity-0" />
  </>
)

// Polished live class node with short name, muted package, status badge, and 4-way paired handles.
const LiveClassNode = ({ data }) => {
  const meta = KIND_META[data.kind] ?? KIND_META.unaffected
  const execDotColor =
    data.execStatus === 'Passed'
      ? '#4ccb8a'
      : data.execStatus === 'Failed' || data.execStatus === 'Error'
        ? '#ff5248'
        : null

  return (
    <div
      title={data.fullId}
      className="group relative flex w-full flex-col gap-1.5 rounded-[10px] px-3.5 py-2.5 text-left transition-all duration-150"
      style={{
        background: meta.bg,
        border: `1.5px ${data.kind === 'removed' ? 'dashed' : 'solid'} ${data.isSelected ? '#ffffff' : meta.border}`,
        borderLeft: `3.5px ${data.kind === 'removed' ? 'dashed' : 'solid'} ${meta.accent}`,
        boxShadow: data.isSelected
          ? `0 0 0 2px rgba(255,255,255,0.22), 0 10px 28px rgba(0,0,0,0.65)`
          : meta.glow !== 'none'
            ? `${meta.glow}, 0 6px 20px rgba(0,0,0,0.45)`
            : '0 6px 20px rgba(0,0,0,0.45)',
        opacity: data.dimmed ? 0.3 : 1,
        cursor: 'pointer',
      }}
    >
      <Handle id="t-in" type="target" position="top" className="!opacity-0" />
      <Handle id="t-out" type="source" position="top" className="!opacity-0" />
      <Handle id="l-in" type="target" position="left" className="!opacity-0" />
      <Handle id="l-out" type="source" position="left" className="!opacity-0" />

      <div className="flex items-center justify-between gap-2">
        <span
          className="inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[9.5px] font-semibold uppercase tracking-[0.04em]"
          style={{
            background: meta.badgeBg,
            color: meta.badgeText,
            border: `1px solid ${meta.badgeBorder}`,
          }}
        >
          <span
            className="h-1.5 w-1.5 rounded-full"
            style={{ background: execDotColor ?? meta.accent }}
          />
          {meta.badge}
        </span>
        {data.distanceLabel && (
          <span className="shrink-0 rounded bg-white/[0.06] px-1.5 py-0.5 font-mono text-[9.5px] tabular-nums text-mute">
            {data.distanceLabel}
          </span>
        )}
      </div>

      <div className="min-w-0">
        <p className="truncate text-[13px] font-semibold tracking-[-0.01em] text-[#f4f4f5]">
          {data.shortName}
        </p>
        <p className="mt-0.5 truncate font-mono text-[10px] text-mute">
          {data.packageName || '(default package)'}
        </p>
      </div>

      {data.moduleName && (
        <span className="w-fit max-w-full truncate rounded border border-line bg-[#0a0a0a] px-1.5 py-0.5 font-mono text-[9.5px] text-mute">
          {data.moduleName}
        </span>
      )}

      <Handle id="r-in" type="target" position="right" className="!opacity-0" />
      <Handle id="r-out" type="source" position="right" className="!opacity-0" />
      <Handle id="b-in" type="target" position="bottom" className="!opacity-0" />
      <Handle id="b-out" type="source" position="bottom" className="!opacity-0" />
    </div>
  )
}

// Custom edge supporting bidirectional/parallel curves without label overlap.
const DependencyEdge = ({
  id,
  sourceX,
  sourceY,
  targetX,
  targetY,
  sourcePosition,
  targetPosition,
  markerEnd,
  style,
  data,
}) => {
  const curveOffset = data?.curveOffset ?? 0
  let edgePath
  let labelX
  let labelY

  if (curveOffset !== 0) {
    const dx = targetX - sourceX
    const dy = targetY - sourceY
    const length = Math.hypot(dx, dy) || 1
    // Perpendicular offset separates opposite directions into clean symmetric arcs.
    const nx = -dy / length
    const ny = dx / length
    const cx = (sourceX + targetX) / 2 + nx * curveOffset
    const cy = (sourceY + targetY) / 2 + ny * curveOffset
    edgePath = `M ${sourceX},${sourceY} Q ${cx},${cy} ${targetX},${targetY}`
    labelX = 0.25 * sourceX + 0.5 * cx + 0.25 * targetX
    labelY = 0.25 * sourceY + 0.5 * cy + 0.25 * targetY
  } else {
    ;[edgePath, labelX, labelY] = getBezierPath({
      sourceX,
      sourceY,
      targetX,
      targetY,
      sourcePosition,
      targetPosition,
      curvature: 0.22,
    })
  }

  const dimmed = Boolean(data?.dimmed)
  const emphasized = Boolean(data?.emphasized)
  const stroke = style?.stroke ?? '#a1a1aa'

  return (
    <>
      <BaseEdge
        id={id}
        path={edgePath}
        markerEnd={markerEnd}
        style={{
          ...style,
          strokeWidth: emphasized ? 2.2 : style?.strokeWidth ?? 1.6,
          opacity: dimmed ? 0.18 : 1,
          transition: 'opacity 150ms ease, stroke-width 150ms ease',
        }}
      />
      <EdgeLabelRenderer>
        <div
          className="nodrag nopan pointer-events-none absolute whitespace-nowrap rounded-full px-2 py-0.5 font-mono text-[9.5px] font-medium tracking-[0.02em]"
          style={{
            transform: `translate(-50%, -50%) translate(${labelX}px, ${labelY}px)`,
            background: '#0d0d0f',
            color: stroke,
            border: `1px ${data?.category === 'synthetic' ? 'dashed' : data?.category === 'historical' ? 'dotted' : 'solid'} ${stroke}66`,
            boxShadow: '0 2px 8px rgba(0,0,0,0.6)',
            opacity: dimmed ? 0.18 : 1,
            transition: 'opacity 150ms ease',
          }}
        >
          {data?.shortLabel}
        </div>
      </EdgeLabelRenderer>
    </>
  )
}

const nodeTypes = { cls: ClassNode, liveCls: LiveClassNode }
const edgeTypes = { depEdge: DependencyEdge }

function LineSwatch({ kind }) {
  const color = kind === 'synthetic' ? '#7c93ff' : kind === 'historical' ? '#ff7b72' : '#a1a1aa'
  const dash = kind === 'synthetic' ? '5 3' : kind === 'historical' ? '2 3' : undefined
  return (
    <svg width="26" height="10" viewBox="0 0 26 10" className="shrink-0" aria-hidden="true">
      <line x1="1" y1="5" x2="19" y2="5" stroke={color} strokeWidth="1.8" strokeDasharray={dash} />
      <polygon points="18,2 25,5 18,8" fill={color} />
    </svg>
  )
}

function NodeDetailsPanel({
  nodeId,
  nodeInfo,
  outgoingEdges,
  incomingEdges,
  onSelectNode,
  onClose,
}) {
  const meta = KIND_META[nodeInfo.kind] ?? KIND_META.unaffected
  const exec = nodeInfo.execResult

  return (
    <aside
      aria-label="Selected class details"
      className="flex min-w-0 flex-col border-t border-line bg-[#0d0d0f] lg:border-l lg:border-t-0"
    >
      <div className="flex items-start justify-between gap-2 border-b border-line px-4 py-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-1.5">
            <span
              className="inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[10px] font-semibold uppercase tracking-[0.04em]"
              style={{
                background: meta.badgeBg,
                color: meta.badgeText,
                border: `1px solid ${meta.badgeBorder}`,
              }}
            >
              <span className="h-1.5 w-1.5 rounded-full" style={{ background: meta.accent }} />
              {meta.badge}
            </span>
          </div>
          <h3 className="mt-2 break-words text-sm font-semibold text-[#f4f4f5]">
            {nodeInfo.shortName}
          </h3>
          <p className="mt-0.5 break-all font-mono text-[11px] text-mute">
            {nodeInfo.packageName || '(default package)'}
          </p>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label="Close details panel"
          className="rounded-md px-1.5 py-0.5 text-sm text-mute transition hover:bg-white/10 hover:text-white"
        >
          ×
        </button>
      </div>

      <div className="flex-1 space-y-4 overflow-y-auto px-4 py-3.5 text-xs">
        <dl className="space-y-2.5">
          {nodeInfo.moduleName && (
            <div>
              <dt className="text-[10.5px] uppercase tracking-[0.04em] text-mute">Module</dt>
              <dd className="mt-0.5 font-mono text-[#f4f4f5]">{nodeInfo.moduleName}</dd>
            </div>
          )}
          <div>
            <dt className="text-[10.5px] uppercase tracking-[0.04em] text-mute">Identifier</dt>
            <dd className="mt-0.5 break-all rounded border border-line bg-[#101011] px-2 py-1 font-mono text-[10.5px] text-white/85">
              {nodeId}
            </dd>
          </div>
          <div className="grid grid-cols-2 gap-2">
            <div>
              <dt className="text-[10.5px] uppercase tracking-[0.04em] text-mute">Impact distance</dt>
              <dd className="mt-0.5 font-mono text-[#f4f4f5]">
                {nodeInfo.isFallbackOnly
                  ? 'Fallback'
                  : nodeInfo.distance != null
                    ? nodeInfo.distance
                    : '—'}
              </dd>
            </div>
            <div>
              <dt className="text-[10.5px] uppercase tracking-[0.04em] text-mute">Edges</dt>
              <dd className="mt-0.5 font-mono tabular-nums text-[#f4f4f5]">
                {outgoingEdges.length + incomingEdges.length}
              </dd>
            </div>
          </div>
        </dl>

        {nodeInfo.selectedTest && (
          <div className="space-y-2 rounded-lg border border-line bg-[#101011] p-3">
            <p className="text-[10.5px] font-semibold uppercase tracking-[0.04em] text-mute">
              Test selection
            </p>
            <div className="flex items-center justify-between gap-2">
              <span className="text-mute">Priority</span>
              <span className="font-medium text-[#f4f4f5]">{nodeInfo.selectedTest.priority}</span>
            </div>
            <div className="flex items-center justify-between gap-2">
              <span className="text-mute">Execution</span>
              <span
                className={`font-medium ${
                  nodeInfo.selectedTest.status === 'Passed'
                    ? 'text-ok'
                    : nodeInfo.selectedTest.status === 'Failed' || nodeInfo.selectedTest.status === 'Error'
                      ? 'text-hot'
                      : 'text-mute'
                }`}
              >
                {nodeInfo.selectedTest.status}
              </span>
            </div>
            {nodeInfo.selectedTest.reason && (
              <div>
                <p className="text-mute">Reason</p>
                <p className="mt-0.5 leading-relaxed text-white/85">
                  {nodeInfo.selectedTest.reason}
                </p>
              </div>
            )}
            {exec && (
              <div className="border-t border-line pt-2 font-mono text-[10.5px] tabular-nums text-mute">
                {exec.testsRun} run · {exec.failures} fail · {exec.errors} err · {exec.executionTimeMs} ms
              </div>
            )}
          </div>
        )}

        <div className="space-y-2">
          <p className="text-[10.5px] font-semibold uppercase tracking-[0.04em] text-mute">
            Depends on ({outgoingEdges.length})
          </p>
          {!outgoingEdges.length ? (
            <p className="text-[11px] text-mute">No outgoing verified edges.</p>
          ) : (
            <ul className="space-y-1.5">
              {outgoingEdges.map((edge) => {
                const targetParsed = parseIdentity(edge.target)
                const eMeta = getEdgeStyleMeta(edge.relationshipType, false)
                return (
                  <li key={`${edge.source}->${edge.target}:${edge.relationshipType}`}>
                    <button
                      type="button"
                      onClick={() => onSelectNode(edge.target)}
                      className="flex w-full items-start justify-between gap-2 rounded-lg border border-line bg-[#101011] px-2.5 py-2 text-left transition hover:border-white/30 hover:bg-white/[0.04]"
                    >
                      <div className="min-w-0">
                        <p className="truncate font-medium text-[#f4f4f5]">{targetParsed.shortName}</p>
                        <p className="truncate font-mono text-[10px] text-mute">
                          {targetParsed.packageName || '(default package)'}
                        </p>
                      </div>
                      <span
                        className="mt-0.5 shrink-0 rounded px-1.5 py-0.5 font-mono text-[9px]"
                        style={{
                          color: eMeta.stroke,
                          border: `1px ${eMeta.category === 'synthetic' ? 'dashed' : eMeta.category === 'historical' ? 'dotted' : 'solid'} ${eMeta.stroke}66`,
                        }}
                      >
                        {eMeta.label}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ul>
          )}
        </div>

        <div className="space-y-2">
          <p className="text-[10.5px] font-semibold uppercase tracking-[0.04em] text-mute">
            Depended on by ({incomingEdges.length})
          </p>
          {!incomingEdges.length ? (
            <p className="text-[11px] text-mute">No incoming verified edges.</p>
          ) : (
            <ul className="space-y-1.5">
              {incomingEdges.map((edge) => {
                const sourceParsed = parseIdentity(edge.source)
                const eMeta = getEdgeStyleMeta(edge.relationshipType, nodeInfo.kind === 'changed')
                return (
                  <li key={`${edge.source}->${edge.target}:${edge.relationshipType}`}>
                    <button
                      type="button"
                      onClick={() => onSelectNode(edge.source)}
                      className="flex w-full items-start justify-between gap-2 rounded-lg border border-line bg-[#101011] px-2.5 py-2 text-left transition hover:border-white/30 hover:bg-white/[0.04]"
                    >
                      <div className="min-w-0">
                        <p className="truncate font-medium text-[#f4f4f5]">{sourceParsed.shortName}</p>
                        <p className="truncate font-mono text-[10px] text-mute">
                          {sourceParsed.packageName || '(default package)'}
                        </p>
                      </div>
                      <span
                        className="mt-0.5 shrink-0 rounded px-1.5 py-0.5 font-mono text-[9px]"
                        style={{
                          color: eMeta.stroke,
                          border: `1px ${eMeta.category === 'synthetic' ? 'dashed' : eMeta.category === 'historical' ? 'dotted' : 'solid'} ${eMeta.stroke}66`,
                        }}
                      >
                        {eMeta.label}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ul>
          )}
        </div>
      </div>
    </aside>
  )
}

function LiveGraphCanvas({
  nodes,
  edges,
  canvasHeight,
  layoutSignature,
  selectedId,
  onNodeClick,
  onPaneClick,
}) {
  const containerRef = useRef(null)
  const { fitView } = useReactFlow()

  const runFitView = useCallback(() => {
    window.requestAnimationFrame(() => {
      fitView({ padding: 0.24, maxZoom: 1.05, duration: 180 })
    })
  }, [fitView])

  useEffect(() => {
    runFitView()
  }, [layoutSignature, selectedId, runFitView])

  useEffect(() => {
    const el = containerRef.current
    if (!el || typeof ResizeObserver === 'undefined') return undefined
    let frame = null
    const observer = new ResizeObserver(() => {
      if (frame !== null) window.cancelAnimationFrame(frame)
      frame = window.requestAnimationFrame(() => {
        fitView({ padding: 0.24, maxZoom: 1.05 })
      })
    })
    observer.observe(el)
    return () => {
      if (frame !== null) window.cancelAnimationFrame(frame)
      observer.disconnect()
    }
  }, [fitView])

  return (
    <div ref={containerRef} className="relative min-w-0" style={{ height: canvasHeight }}>
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        edgeTypes={edgeTypes}
        colorMode="dark"
        fitView
        fitViewOptions={{ padding: 0.24, maxZoom: 1.05 }}
        minZoom={0.35}
        maxZoom={1.35}
        nodesConnectable={false}
        nodesDraggable={false}
        preventScrolling={false}
        onNodeClick={onNodeClick}
        onPaneClick={onPaneClick}
        style={{ background: '#0a0a0a' }}
      >
        <Background color="#1c1c1f" gap={20} size={1} />
        <Controls showInteractive={false} />
      </ReactFlow>
      {!selectedId && (
        <div className="pointer-events-none absolute right-3 top-3 rounded-full border border-line bg-[#101011]/90 px-2.5 py-1 text-[10.5px] text-mute backdrop-blur-sm">
          Click a node to inspect dependencies
        </div>
      )}
    </div>
  )
}

function LiveGraph({ report }) {
  const [selectedId, setSelectedId] = useState(null)

  const model = useMemo(() => {
    const rawEdges = report.dependencyEdges
    if (rawEdges == null) return { state: 'legacy' }

    const validEdges = rawEdges.filter(
      (e) =>
        e &&
        typeof e.source === 'string' &&
        e.source.length > 0 &&
        typeof e.target === 'string' &&
        e.target.length > 0 &&
        e.source !== e.target &&
        ALL_RELATIONSHIP_TYPES.has(e.relationshipType),
    )

    if (!validEdges.length) return { state: 'empty' }

    const impacted = report.impactedClasses ?? {}
    const selectedList = Array.isArray(report.selected) ? report.selected : []
    const selectedById = new Map(selectedList.map((t) => [t.test, t]))
    const fallbackSelectedIds = new Set(
      selectedList
        .filter((t) => typeof t.reason === 'string' && t.reason.startsWith('Fallback:'))
        .map((t) => t.test),
    )
    const execById = new Map(
      (report.testsExecuted && Array.isArray(report.executionResults) ? report.executionResults : []).map(
        (item) => [item.testClass, item],
      ),
    )
    const removedTargetIds = new Set(
      validEdges
        .filter((e) => HISTORICAL_TYPES.has(e.relationshipType))
        .map((e) => e.target),
    )

    const nodeIdSet = new Set()
    for (const e of validEdges) {
      nodeIdSet.add(e.source)
      nodeIdSet.add(e.target)
    }
    const nodeIds = Array.from(nodeIdSet).sort((a, b) => a.localeCompare(b))

    const classifyNode = (id) => {
      const dist = impacted[id]
      if (dist === 0 && !fallbackSelectedIds.has(id)) return 'changed'
      if (selectedById.has(id)) return 'selected'
      if (removedTargetIds.has(id)) return 'removed'
      if (typeof dist === 'number' && dist > 0) return 'affected'
      return 'unaffected'
    }

    const knownDistances = nodeIds
      .filter((id) => typeof impacted[id] === 'number' && impacted[id] >= 0 && !fallbackSelectedIds.has(id))
      .map((id) => impacted[id])
    const fallbackColumn = knownDistances.length ? Math.max(...knownDistances) + 1 : 0

    const columns = new Map()
    for (const id of nodeIds) {
      const dist = impacted[id]
      const col =
        typeof dist === 'number' && dist >= 0 && !fallbackSelectedIds.has(id)
          ? dist
          : fallbackColumn
      if (!columns.has(col)) columns.set(col, [])
      columns.get(col).push(id)
    }

    const sortedColumnKeys = Array.from(columns.keys()).sort((a, b) => a - b)
    const maxRows = Math.max(...sortedColumnKeys.map((k) => columns.get(k).length))
    const totalHeight = Math.max(NODE_HEIGHT_EST, (maxRows - 1) * ROW_SPACING + NODE_HEIGHT_EST)

    const positionById = new Map()
    const infoById = new Map()
    const baseNodes = []

    sortedColumnKeys.forEach((colKey, colIndex) => {
      const members = columns.get(colKey).sort((a, b) => a.localeCompare(b))
      const colHeight = (members.length - 1) * ROW_SPACING + NODE_HEIGHT_EST
      const yOffset = (totalHeight - colHeight) / 2

      members.forEach((id, rowIndex) => {
        const parsed = parseIdentity(id)
        const kind = classifyNode(id)
        const dist = typeof impacted[id] === 'number' ? impacted[id] : null
        const isFallbackOnly = fallbackSelectedIds.has(id)
        const selectedTest = selectedById.get(id) ?? null
        const execResult = execById.get(id) ?? null
        const position = {
          x: colIndex * COL_SPACING,
          y: yOffset + rowIndex * ROW_SPACING,
        }

        positionById.set(id, position)
        infoById.set(id, {
          ...parsed,
          kind,
          distance: dist,
          isFallbackOnly,
          selectedTest,
          execResult,
        })

        baseNodes.push({
          id,
          type: 'liveCls',
          position,
          data: {
            fullId: id,
            shortName: parsed.shortName,
            packageName: parsed.packageName,
            moduleName: parsed.moduleName,
            kind,
            distanceLabel: !isFallbackOnly && dist != null ? `d=${dist}` : null,
            execStatus: selectedTest?.status ?? execResult?.status ?? null,
          },
          style: {
            width: NODE_WIDTH,
            padding: 0,
            border: 'none',
            background: 'transparent',
          },
        })
      })
    })

    // Detect overlapping / bidirectional pairs and arc them symmetrically.
    const pairGroups = new Map()
    for (const e of validEdges) {
      const key = e.source < e.target ? `${e.source}\0${e.target}` : `${e.target}\0${e.source}`
      if (!pairGroups.has(key)) pairGroups.set(key, [])
      pairGroups.get(key).push(e)
    }

    const baseEdges = []
    for (const group of pairGroups.values()) {
      const sortedGroup = [...group].sort(
        (a, b) =>
          a.source.localeCompare(b.source) ||
          a.target.localeCompare(b.target) ||
          a.relationshipType.localeCompare(b.relationshipType),
      )
      sortedGroup.forEach((e, idx) => {
        const meta = getEdgeStyleMeta(e.relationshipType, infoById.get(e.target)?.kind === 'changed')
        const handles = chooseHandles(positionById.get(e.source), positionById.get(e.target))
        let curveOffset = 0
        if (sortedGroup.length > 1) {
          const step = idx - (sortedGroup.length - 1) / 2
          const directionFlip = e.source < e.target ? 1 : -1
          curveOffset = step * 140 * directionFlip
          if (curveOffset === 0) curveOffset = 70 * directionFlip
        }
        baseEdges.push({
          id: `${e.source}->${e.target}:${e.relationshipType}`,
          type: 'depEdge',
          source: e.source,
          target: e.target,
          ...handles,
          markerEnd: {
            type: MarkerType.ArrowClosed,
            color: meta.stroke,
            width: 15,
            height: 15,
          },
          style: {
            stroke: meta.stroke,
            strokeWidth: 1.6,
            strokeDasharray: meta.strokeDasharray,
          },
          data: {
            shortLabel: meta.shortLabel,
            category: meta.category,
            curveOffset,
          },
        })
      })
    }

    const hasHistorical = validEdges.some((e) => HISTORICAL_TYPES.has(e.relationshipType))
    const capWarning = Array.isArray(report.warnings)
      ? report.warnings.find((w) => typeof w === 'string' && w.includes('Dependency graph edges capped at'))
      : null
    const impactedCount = Object.keys(impacted).length
    const unlinkedCount = Math.max(0, impactedCount - nodeIds.length)
    const canvasHeight = Math.min(540, Math.max(250, maxRows * ROW_SPACING + 128))
    const layoutSignature = `${report.id ?? ''}:${nodeIds.length}:${validEdges.length}:${sortedColumnKeys.join(',')}`

    return {
      state: 'ready',
      nodeIds,
      infoById,
      baseNodes,
      baseEdges,
      validEdges,
      hasHistorical,
      capWarning,
      unlinkedCount,
      canvasHeight,
      layoutSignature,
    }
  }, [report])

  const activeSelectedId =
    model.state === 'ready' && selectedId && model.infoById.has(selectedId) ? selectedId : null

  useEffect(() => {
    if (!activeSelectedId) return undefined
    const onKeyDown = (event) => {
      if (event.key === 'Escape') setSelectedId(null)
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [activeSelectedId])

  const { nodes, edges, outgoingEdges, incomingEdges } = useMemo(() => {
    if (model.state !== 'ready') {
      return { nodes: [], edges: [], outgoingEdges: [], incomingEdges: [] }
    }
    if (!activeSelectedId) {
      return {
        nodes: model.baseNodes,
        edges: model.baseEdges,
        outgoingEdges: [],
        incomingEdges: [],
      }
    }

    const neighborIds = new Set([activeSelectedId])
    const out = []
    const inc = []
    for (const e of model.validEdges) {
      if (e.source === activeSelectedId) {
        neighborIds.add(e.target)
        out.push(e)
      }
      if (e.target === activeSelectedId) {
        neighborIds.add(e.source)
        inc.push(e)
      }
    }

    const nextNodes = model.baseNodes.map((n) => ({
      ...n,
      data: {
        ...n.data,
        isSelected: n.id === activeSelectedId,
        dimmed: !neighborIds.has(n.id),
      },
    }))

    const nextEdges = model.baseEdges.map((e) => {
      const connected = e.source === activeSelectedId || e.target === activeSelectedId
      return {
        ...e,
        data: {
          ...e.data,
          emphasized: connected,
          dimmed: !connected,
        },
      }
    })

    return { nodes: nextNodes, edges: nextEdges, outgoingEdges: out, incomingEdges: inc }
  }, [model, activeSelectedId])

  if (model.state === 'legacy') {
    return (
      <div className="flex h-[240px] flex-col items-center justify-center gap-2 px-6 text-center">
        <p className="text-sm font-medium">Dependency graph unavailable</p>
        <p className="max-w-md text-xs text-mute">
          This analysis does not include dependency edge relationships (legacy result format). No connections are fabricated.
        </p>
      </div>
    )
  }

  if (model.state === 'empty') {
    return (
      <div className="flex h-[240px] flex-col items-center justify-center gap-2 px-6 text-center">
        <p className="text-sm font-medium">No verified dependency edges</p>
        <p className="max-w-md text-xs text-mute">
          No verified class-to-class dependency relationships were found within the impacted subgraph for this analysis. No connections are fabricated.
        </p>
      </div>
    )
  }

  return (
    <div className="overflow-hidden rounded-b-[10px]">
      <div className={activeSelectedId ? 'grid lg:grid-cols-[minmax(0,1fr)_320px]' : ''}>
        <ReactFlowProvider>
          <LiveGraphCanvas
            nodes={nodes}
            edges={edges}
            canvasHeight={model.canvasHeight}
            layoutSignature={model.layoutSignature}
            selectedId={activeSelectedId}
            onNodeClick={(_event, node) =>
              setSelectedId((prev) => (prev === node.id ? null : node.id))
            }
            onPaneClick={() => setSelectedId(null)}
          />
        </ReactFlowProvider>

        {activeSelectedId && (
          <NodeDetailsPanel
            nodeId={activeSelectedId}
            nodeInfo={model.infoById.get(activeSelectedId)}
            outgoingEdges={outgoingEdges}
            incomingEdges={incomingEdges}
            onSelectNode={setSelectedId}
            onClose={() => setSelectedId(null)}
          />
        )}
      </div>

      <div className="space-y-2.5 border-t border-line bg-[#0d0d0f] px-4 py-3 text-xs text-mute">
        <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
          {[
            ['changed', 'Changed Class'],
            ['affected', 'Affected Class'],
            ['selected', 'Selected Test'],
            ...(model.hasHistorical ? [['removed', 'Removed / Renamed']] : []),
          ].map(([k, label]) => (
            <span key={k} className="inline-flex items-center gap-1.5">
              <span
                className="h-2.5 w-2.5 rounded-sm"
                style={{ background: COLORS[k] }}
              />
              {label}
            </span>
          ))}
        </div>

        <div className="flex flex-wrap items-center gap-x-5 gap-y-2 border-t border-line/70 pt-2">
          <span className="inline-flex items-center gap-2">
            <LineSwatch kind="actual" />
            <span>Actual dependency <span className="text-white/55">(IMPORT · REFERENCE · SUPERTYPE)</span></span>
          </span>
          <span className="inline-flex items-center gap-2">
            <LineSwatch kind="synthetic" />
            <span>Synthetic propagation <span className="text-white/55">(SUBTYPE_PROPAGATION · IMPL_CONVENTION)</span></span>
          </span>
          <span className="inline-flex items-center gap-2">
            <LineSwatch kind="historical" />
            <span>Historical <span className="text-white/55">(REMOVED_OR_RENAMED)</span></span>
          </span>
        </div>

        <p className="text-[11px] text-mute">
          Direction: <span className="font-mono text-white/80">source → target</span> means{' '}
          <span className="text-white/80">source depends on target</span> (impact flows in the opposite direction).
          {' '}Showing <span className="tabular-nums text-white/80">{model.nodeIds.length}</span> class{model.nodeIds.length === 1 ? '' : 'es'} and{' '}
          <span className="tabular-nums text-white/80">{model.validEdges.length}</span> verified edge{model.validEdges.length === 1 ? '' : 's'}
          {model.unlinkedCount > 0
            ? ` (${model.unlinkedCount} impacted class${model.unlinkedCount === 1 ? '' : 'es'} without edges in subgraph).`
            : '.'}
        </p>
        {model.capWarning && <p className="text-[11px] text-warn">{model.capWarning}</p>}
      </div>
    </div>
  )
}

export default function Graph({ report }) {
  if (report?.isLive) {
    return <LiveGraph report={report} />
  }
  if (!report?.classes) {
    return (
      <div className="flex h-[240px] flex-col items-center justify-center gap-2 px-6 text-center">
        <p className="text-sm font-medium">Dependency graph unavailable</p>
        <p className="max-w-md text-xs text-mute">
          The backend provides impacted classes and dependency distances only, without dependency edge relationships. No connections are fabricated.
        </p>
      </div>
    )
  }

  const { changed, affected, unaffected } = report.classes
  const node = (id, kind, x, y) => ({
    id, type: 'cls', position: { x, y }, data: { label: id },
    style: { width: 190, padding: 10, textAlign: 'center', fontSize: 12, borderRadius: 8, background: '#101011', color: kind === 'unaffected' ? '#99999e' : '#f4f4f5', border: `1.5px solid ${COLORS[kind]}`, boxShadow: kind === 'changed' ? '0 0 22px #ff524855' : 'none' },
  })
  const prod = [changed, ...affected, ...unaffected]
  const tests = [...report.selected, ...report.skipped]
  const nodes = [
    ...prod.map((c, i) => node(c, i === 0 ? 'changed' : affected.includes(c) ? 'affected' : 'unaffected', 0, i * 75)),
    ...tests.map((t, i) => node(t.test, report.selected.includes(t) ? 'selected' : 'unaffected', 330, i * 75)),
  ]
  const edge = (source, target, hot, extra) => ({ id: `${source}-${target}`, source, target, animated: hot, style: { stroke: hot ? '#ff5248' : '#3a3a40' }, ...extra })
  const dependency = { sourceHandle: 'bottom', targetHandle: 'top' }
  const edges = [
    // production dependency chain: impact flows from the changed class upward
    edge(changed, affected[0], true, dependency),
    edge(affected[0], affected[1], true, dependency),
    ...tests.map((t) => edge(t.prod, t.test, report.selected.includes(t), { sourceHandle: 'right', targetHandle: 'left' })),
  ]

  return (
    <div>
      <div className="h-[420px]">
        <ReactFlow nodes={nodes} edges={edges} nodeTypes={nodeTypes} colorMode="dark" fitView nodesConnectable={false} preventScrolling={false} style={{ background: '#0a0a0a' }}>
          <Background color="#222224" />
          <Controls showInteractive={false} />
        </ReactFlow>
      </div>
      <div className="flex flex-wrap gap-4 border-t border-line px-4 py-3 text-xs text-mute">
        {[['changed', 'Changed class'], ['affected', 'Affected dependency'], ['selected', 'Selected test'], ['unaffected', 'Unaffected']].map(([k, label]) => (
          <span key={k} className="flex items-center gap-1.5"><span className="h-2.5 w-2.5 rounded-sm" style={{ background: COLORS[k] }} />{label}</span>
        ))}
      </div>
    </div>
  )
}
