import { Background, Controls, Handle, ReactFlow } from '@xyflow/react'
import '@xyflow/react/dist/style.css'

const COLORS = { changed: '#ff5248', affected: '#e5a94f', selected: '#ffffff', unaffected: '#55555b' }

// side handles link a class to its test; top and bottom handles carry the dependency chain
const ClassNode = ({ data }) => (
  <>
    <Handle id="top" type="target" position="top" className="!opacity-0" />
    <Handle id="left" type="target" position="left" className="!opacity-0" />
    {data.label}
    <Handle id="right" type="source" position="right" className="!opacity-0" />
    <Handle id="bottom" type="source" position="bottom" className="!opacity-0" />
  </>
)
const nodeTypes = { cls: ClassNode }

export default function Graph({ report }) {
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
