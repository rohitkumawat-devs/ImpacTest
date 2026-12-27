// The logo file goes in public/impactest-logo.png. To use another format, change the name here.
const SRC = `${import.meta.env.BASE_URL}impactest-logo.png`

export default function Logo() {
  return (
    <span className="inline-flex items-center gap-2">
      <img src={SRC} alt="" className="h-7 w-auto" onError={(e) => { e.currentTarget.style.display = 'none' }} />
      <span>ImpacTest</span>
    </span>
  )
}
