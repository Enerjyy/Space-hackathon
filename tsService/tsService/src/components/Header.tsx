export function Header() {
  return (
    <header className="chat-header">
      <div className="chat-header__bar">
        <div className="chat-header__logo" aria-hidden="true">
          <svg width="30" height="30" viewBox="0 0 30 30" fill="none">
            <path
              d="M24 9.5A11 11 0 1 0 25.5 18"
              stroke="#17803F"
              strokeWidth="3.4"
              strokeLinecap="round"
            />
            <path
              d="M10.5 14.5l4.2 4 9-8"
              stroke="#0B6FBF"
              strokeWidth="3.2"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </svg>
        </div>
        <div className="chat-header__titles">
          <div className="chat-header__title">Ассистент банка</div>
          <div className="chat-header__subtitle">ИИ · отвечает сразу</div>
        </div>
      </div>
      <div className="chat-header__stripe" />
    </header>
  )
}