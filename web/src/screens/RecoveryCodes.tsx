// nexxo-fp: b7d417e6
export default function RecoveryCodes({ codes, onSaved }: { codes: string[]; onSaved: () => void }) {
  return (
    <main>
      <h1>Recovery codes</h1>
      <p>Save these now. They are shown only once. Each one works once if you lose your passkey.</p>
      <ul className="codes">
        {codes.map((code) => (
          <li key={code}>
            <code>{code}</code>
          </li>
        ))}
      </ul>
      <button type="button" onClick={onSaved}>
        I saved my codes
      </button>
    </main>
  )
}
