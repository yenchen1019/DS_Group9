import React, { useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'

function App() {
  const [keyword, setKeyword] = useState('')
  const [results, setResults] = useState([])
  const [hasSearched, setHasSearched] = useState(false)
  const [isLoading, setIsLoading] = useState(false)
  const [error, setError] = useState('')
  const inputRef = useRef(null)

  async function submitSearch(event) {
    event?.preventDefault()
    const query = keyword.trim()
    if (!query || isLoading) return

    setHasSearched(true)
    setIsLoading(true)
    setError('')
    setResults([])

    try {
      const response = await fetch(`/api/search?q=${encodeURIComponent(query)}`)
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || '搜尋失敗')
      setResults(Array.isArray(data.results) ? data.results : [])
    } catch (searchError) {
      setError(searchError.message || '搜尋失敗')
    } finally {
      setIsLoading(false)
    }
  }

  return (
    <main className="movie-page">
      <div className="theater-backdrop" aria-hidden="true" />

      <section className="cinema-heading" data-node-id="17:4">
        <p className="cinema-overline" data-node-id="17:7">走進光影的世界</p>
        <h1 data-node-id="17:8">電影搜尋</h1>
        <p className="cinema-introduction" data-node-id="17:9">郁見電影，漫遊四方</p>
      </section>

      <form className="search-panel" onSubmit={submitSearch} data-node-id="17:5">
        <label htmlFor="movie-search">關鍵字搜尋</label>
        <div className="search-controls" data-node-id="17:11">
          <div className="search-input-wrap" data-node-id="17:12">
            <img className="search-icon" src="/assets/search-icon.svg" alt="" aria-hidden="true" data-node-id="17:13" />
            <input
              ref={inputRef}
              id="movie-search"
              type="search"
              value={keyword}
              onChange={(event) => setKeyword(event.target.value)}
              placeholder="請輸入關鍵字…"
              autoComplete="off"
              aria-label="電影關鍵字"
            />
          </div>
          <button type="submit" disabled={isLoading || !keyword.trim()} data-node-id="17:17">
            {isLoading ? '搜尋中' : '搜尋'}
          </button>
        </div>
      </form>

      <section className="search-results" data-node-id="17:6">
        <header className="results-heading" data-node-id="17:19">
          <h2 data-node-id="17:20">搜尋結果</h2>
          <div className="warm-divider" data-node-id="17:21" />
        </header>

        {!hasSearched && (
          <div className="empty-state" data-node-id="17:22">
            <div className="magnifier-circle" data-node-id="17:23">
              <img src="/assets/search-magnifier.svg" alt="" aria-hidden="true" data-node-id="17:24" />
            </div>
            <p data-node-id="17:29">在上方輸入關鍵字，即可查看符合的搜尋結果。</p>
          </div>
        )}

        {isLoading && (
          <div className="empty-state state-message" role="status">
            <span className="loading-ring" aria-hidden="true" />
            <p>正在搜尋符合的電影相關內容。</p>
          </div>
        )}

        {!isLoading && error && (
          <div className="empty-state state-message" role="alert">
            <p>{error}</p>
          </div>
        )}

        {!isLoading && !error && hasSearched && results.length === 0 && (
          <div className="empty-state state-message">
            <p>沒有符合的結果。</p>
          </div>
        )}

        {!isLoading && !error && results.length > 0 && (
          <div className="result-list">
            {results.map((result, index) => (
              <a
                className="result-item"
                href={result.url}
                target="_blank"
                rel="noreferrer"
                key={`${result.url}-${index}`}
              >
                <div className="result-copy">
                  <h3>{result.title || '未命名頁面'}</h3>
                  {result.snippet && <p>{result.snippet}</p>}
                  <span>{result.url}</span>
                </div>
              </a>
            ))}
          </div>
        )}
      </section>
    </main>
  )
}

createRoot(document.getElementById('root')).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
)
