import { useEffect, useRef, useState } from 'react'

const pad = (n) => String(n).padStart(2, '0')
const fmtScore = (n) => Number(n || 0).toLocaleString('zh-TW', { maximumFractionDigits: 1 })

// 搜尋時布幕合上並顯示進度，結果回來再拉開
const LOADING_STEPS = ['送出搜尋', '下載候選網站', '建網站樹、計算分數', '語意分析、找延伸詞', '重新排名']

function Curtains({ phase, step }) {
  return (
    <div className={`curtain-stage is-${phase}`} aria-hidden="true">
      <div className="curtain curtain-left"><span /></div>
      <div className="curtain curtain-right"><span /></div>
      {phase === 'closed' && (
        <div className="curtain-message">
          <span>NOW LOADING</span>
          <strong>搜尋中…</strong>
          <p>正在{LOADING_STEPS[step]}</p>
        </div>
      )}
    </div>
  )
}

function ScoreBars({ explanation }) {
  if (!explanation) return null
  const values = [
    ['查詢相關', explanation.topic, 'gold'],
    ['電影詞', explanation.movie, 'amber'],
    ['標題加權', explanation.title, 'cream'],
    ['負面詞', Math.abs(explanation.negative), 'red'],
    ['子網頁', explanation.children, 'blue']
  ]
  const positive = values.reduce((sum, [, value]) => sum + Math.max(0, value || 0), 0) || 1

  return (
    <div className="score-explanation">
      <div className="explanation-title">為什麼排這裡？分數說明</div>
      <div className="score-track">
        {values.map(([label, value, cls]) => {
          const width = value > 0 ? Math.max(2, (value / positive) * 100) : 0
          return <span key={label} className={`score-part ${cls}`} style={{ width: `${width}%` }} title={`${label} ${fmtScore(value)}`} />
        })}
      </div>
      <div className="score-legend">
        {values.map(([label, value]) => <span key={label}>{label} <b>{fmtScore(value)}</b></span>)}
      </div>
      {explanation.siteRule && <div className="site-rule">網站加權：{explanation.siteRule}</div>}
    </div>
  )
}

function TicketCard({ item, index, searchQuery }) {
  const move = item.originalRank > 0 ? item.originalRank - item.rank : 0
  const moveLabel = move > 0 ? `▲ ${move}` : move < 0 ? `▼ ${Math.abs(move)}` : '＝ 0'
  return (
    <article className="ticket-card">
      <aside className="ticket-rank">
        <div className="rank-number">{pad(item.rank)}</div>
        <div className={`rank-move ${move > 0 ? 'up' : ''}`}>{moveLabel}</div>
        {/* 原排名：我們送出的搜尋（例如「雞 電影」）裡 Google 原本的名次；第 11 名以後是延伸詞等後續搜尋才找到的 */}
        <div className="original-rank" title={item.originalRank > 10 ? '延伸詞等後續搜尋才找到的網頁' : `Google 搜「${searchQuery}」時排第 ${item.originalRank} 名`}>
          {!item.originalRank ? <>新找到</> : item.originalRank <= 10
            ? <><small>Google</small>第 {item.originalRank} 名</>
            : <><small>延伸搜尋</small>才找到</>}
        </div>
      </aside>
      <div className="ticket-main">
        <div className="ticket-tags">
          <span className="type-tag">{item.typeLabel}</span>
          {item.baselineRank ? <span className="direct-tag">直接 Google #{item.baselineRank}</span> : <span className="direct-tag absent">直接 Google 前 5 名沒有</span>}
        </div>
        <h3>{item.title || '（無標題）'}</h3>
        <a className="result-url" href={item.url} target="_blank" rel="noreferrer">{item.url}</a>
        {item.snippet && <p className="snippet">{item.snippet}</p>}
        <div className="keyword-tags">
          {(item.keywords || []).slice(0, 8).map((keyword) => <span key={keyword.name}>{keyword.name}×{keyword.count}</span>)}
        </div>
        <ScoreBars explanation={item.scoreExplanation} />
      </div>
      <aside className="ticket-score">
        <span>總分</span>
        <strong>{fmtScore(item.score)}</strong>
      </aside>
    </article>
  )
}

function ComparisonCards({ data }) {
  // 跟電影有關：電影、紀錄片、電影周邊。講電影的影片（預告、片段）後端已經分成「電影」，
  // 剩下分成「影片」的是一般影片（新聞、美食…），不算
  const RELATED_TYPES = ['電影', '紀錄片', '周邊']
  const movieCount = (items = []) => items.filter((item) => RELATED_TYPES.includes(item.typeLabel)).length
  return (
    <section className="duel-board">
      <article className="duel-card direct-card">
        <div className="duel-heading">
          <span className="duel-eyebrow">直接搜尋</span>
          <h2>直接 Google 前 5 名</h2>
        </div>
        <div className="movie-count"><strong>{movieCount(data.baseline)} / 5</strong><span>筆跟電影有關</span></div>
      </article>
      <article className="duel-card ours-card">
        <div className="duel-heading">
          <span className="duel-eyebrow">重新排名</span>
          <h2>郁見電影 前 5 名</h2>
        </div>
        <div className="movie-count"><strong>{movieCount(data.results)} / 5</strong><span>筆跟電影有關</span></div>
      </article>
    </section>
  )
}

function ReelLog({ data }) {
  if (!data) return null
  const steps = [
    ['01', '查詢', data.searchQuery],
    ['02', '實際搜尋', data.secondQuery || data.searchQuery],
    ['03', '語意分析延伸詞', data.extendedTerms?.length ? data.extendedTerms.join('、') : '無'],
    ['04', '候選網站數', `${data.candidateCount || 0} 筆`],
    ['05', '重新排名前 5 名', `${data.results?.length || 0} 筆`]
  ]
  return (
    <section className="reel-log">
      <div className="reel-steps">
        {steps.map(([num, label, value], index) => (
          <div className="reel-step" key={num}>
            <span className="reel-num">{num}</span>
            <div><small>{label}</small><strong>{value}</strong></div>
            {index < steps.length - 1 && <i>›</i>}
          </div>
        ))}
      </div>
      <div className="elapsed">
        <strong>{data.elapsedMillis || 0}<small>ms</small></strong>
        <span>{data.cached ? '⚡ 使用快取' : '全新搜尋'}</span>
      </div>
    </section>
  )
}

function FilmStrip({ baseline }) {
  return (
    <aside className="film-strip">
      <div className="film-holes top">{'●  '.repeat(14)}</div>
      <h2>直接 Google <span>前 5 名</span></h2>
      <div className="film-list">
        {(baseline || []).map((item, index) => (
          <article key={`${item.url}-${index}`}>
            <span className="film-number">{pad(index + 1)}</span>
            <div>
              <h3>{item.title || '（無標題）'}</h3>
              <p><span className={item.typeLabel === '電影' ? 'is-movie' : ''}>{item.typeLabel}</span></p>
            </div>
          </article>
        ))}
        {!baseline?.length && <p className="empty-film">尚無直接搜尋資料</p>}
      </div>
      <div className="film-holes bottom">{'●  '.repeat(14)}</div>
    </aside>
  )
}

export default function App() {
  const [query, setQuery] = useState('')
  const [data, setData] = useState(null)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const [soundOn, setSoundOn] = useState(true)
  const [curtainKey, setCurtainKey] = useState(0)
  const [curtain, setCurtain] = useState('none')   // none：沒有布幕；closed：搜尋中合上；opening：結果回來拉開
  const [loadingStep, setLoadingStep] = useState(0)
  const reducedMotion = typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches

  useEffect(() => {
    if (curtain !== 'closed') return undefined
    setLoadingStep(0)
    const timer = window.setInterval(() => {
      setLoadingStep((step) => Math.min(step + 1, LOADING_STEPS.length - 1))
    }, 2500)
    return () => window.clearInterval(timer)
  }, [curtain])
  const audioRef = useRef(null)

  // 頒獎典禮風格的音效（自己合成，不是金馬獎的配樂）：搜尋時小鼓滾奏，結果揭曉時鈸＋銅管號角
  const rollRef = useRef(null)
  const soundAllowed = () => soundOn && !window.matchMedia('(prefers-reduced-motion: reduce)').matches

  const getAudio = () => {
    const Context = window.AudioContext || window.webkitAudioContext
    if (!Context) return null
    const ctx = audioRef.current || new Context()
    audioRef.current = ctx
    if (ctx.state === 'suspended') ctx.resume()
    return ctx
  }

  const noiseBuffer = (ctx, seconds) => {
    const buffer = ctx.createBuffer(1, Math.floor(ctx.sampleRate * seconds), ctx.sampleRate)
    const samples = buffer.getChannelData(0)
    for (let i = 0; i < samples.length; i++) samples[i] = Math.random() * 2 - 1
    return buffer
  }

  // 小鼓滾奏：每秒約 16 下，音量慢慢變大，最多滾 60 秒
  const startDrumroll = () => {
    if (!soundAllowed()) return
    const ctx = getAudio()
    if (!ctx) return
    const master = ctx.createGain()
    master.gain.setValueAtTime(0.0001, ctx.currentTime)
    master.gain.exponentialRampToValueAtTime(0.05, ctx.currentTime + 0.4)
    master.gain.linearRampToValueAtTime(0.12, ctx.currentTime + 20)
    master.connect(ctx.destination)
    const hit = noiseBuffer(ctx, 0.08)
    for (let t = 0; t < 60; t += 1 / 16) {
      const source = ctx.createBufferSource()
      source.buffer = hit
      const band = ctx.createBiquadFilter()
      band.type = 'bandpass'
      band.frequency.value = 1700
      band.Q.value = 0.9
      const g = ctx.createGain()
      const at = ctx.currentTime + t
      g.gain.setValueAtTime(0.9 + Math.random() * 0.2, at)
      g.gain.exponentialRampToValueAtTime(0.0001, at + 0.07)
      source.connect(band).connect(g).connect(master)
      source.start(at)
      source.stop(at + 0.08)
    }
    rollRef.current = master
  }

  const stopDrumroll = () => {
    const master = rollRef.current
    const ctx = audioRef.current
    rollRef.current = null
    if (!master || !ctx) return
    master.gain.cancelScheduledValues(ctx.currentTime)
    master.gain.setValueAtTime(master.gain.value, ctx.currentTime)
    master.gain.exponentialRampToValueAtTime(0.0001, ctx.currentTime + 0.15)
    window.setTimeout(() => master.disconnect(), 300)
  }

  // 揭曉：鈸一聲，接著銅管號角「噹、噹、噹——噹！」
  const playFanfare = () => {
    if (!soundAllowed()) return
    const ctx = getAudio()
    if (!ctx) return
    const now = ctx.currentTime

    const cymbal = ctx.createBufferSource()
    cymbal.buffer = noiseBuffer(ctx, 2)
    const high = ctx.createBiquadFilter()
    high.type = 'highpass'
    high.frequency.value = 5000
    const cg = ctx.createGain()
    cg.gain.setValueAtTime(0.18, now)
    cg.gain.exponentialRampToValueAtTime(0.0001, now + 1.8)
    cymbal.connect(high).connect(cg).connect(ctx.destination)
    cymbal.start(now)

    const brass = (freqs, at, length, level) => {
      const lp = ctx.createBiquadFilter()
      lp.type = 'lowpass'
      lp.frequency.setValueAtTime(900, at)
      lp.frequency.linearRampToValueAtTime(2600, at + 0.08)
      const g = ctx.createGain()
      g.gain.setValueAtTime(0.0001, at)
      g.gain.exponentialRampToValueAtTime(level, at + 0.04)
      g.gain.setValueAtTime(level, at + length - 0.08)
      g.gain.exponentialRampToValueAtTime(0.0001, at + length)
      lp.connect(g).connect(ctx.destination)
      freqs.forEach((f) => {
        ;[-6, 6].forEach((cents) => {
          const o = ctx.createOscillator()
          o.type = 'sawtooth'
          o.frequency.value = f
          o.detune.value = cents
          o.connect(lp)
          o.start(at)
          o.stop(at + length)
        })
      })
    }
    // 降 B 大調的號角：三個短音再一個長和弦
    brass([233.08, 293.66, 349.23], now + 0.05, 0.16, 0.035)
    brass([233.08, 293.66, 349.23], now + 0.25, 0.16, 0.035)
    brass([233.08, 293.66, 349.23], now + 0.45, 0.16, 0.035)
    brass([233.08, 293.66, 349.23, 466.16], now + 0.68, 1.5, 0.04)
  }

  const search = async (event) => {
    event?.preventDefault()
    const term = query.trim()
    if (!term) return
    setLoading(true)
    setError('')
    if (!reducedMotion) {
      setCurtainKey((key) => key + 1)
      setCurtain('closed')
    }
    startDrumroll()

    try {
      const controller = new AbortController()
      const timeoutId = window.setTimeout(() => controller.abort(), 180000)
      let response
      try {
        response = await fetch(`/api/search?q=${encodeURIComponent(term)}`, { signal: controller.signal })
      } finally {
        window.clearTimeout(timeoutId)
      }
      const payload = await response.json()
      if (!response.ok) throw new Error(payload.error || '搜尋失敗')
      setData(payload)
      stopDrumroll()
      playFanfare()
    } catch (caught) {
      setError(caught.name === 'AbortError' ? '搜尋逾時，請稍後再試或縮短關鍵字' : caught.message)
    } finally {
      stopDrumroll()
      setLoading(false)
      // 成功或失敗都拉開布幕，不會卡在關著的狀態
      if (!reducedMotion) {
        setCurtainKey((key) => key + 1)
        setCurtain('opening')
      }
    }
  }

  return (
    <main className="cinema-shell">
      <header className="theater-header">
        <div className="spotlight spotlight-left" /><div className="spotlight spotlight-center" /><div className="spotlight spotlight-right" />
        <div className="bulb-row bulb-top" />
        <div className="header-content">
          <div className="now-showing">NOW SHOWING · 電影精準搜尋引擎</div>
          <h1>郁見電影，漫遊四方</h1>
          <p>輸入片名、人名、類型或劇情，找到四方映像的完整答案。</p>
          <form className="search-row" onSubmit={search}>
            <input value={query} onChange={(event) => setQuery(event.target.value)} placeholder="輸入電影關鍵字" aria-label="搜尋電影" />
            <button className="open-button" type="submit" disabled={loading}>{loading ? '搜尋中…' : '▶ 開演'}</button>
            <button className="sound-button" type="button" onClick={() => { if (soundOn) stopDrumroll(); setSoundOn((value) => !value) }}>音效：{soundOn ? '開' : '關'}</button>
          </form>
        </div>
        <div className="bulb-row bulb-bottom" />
      </header>

      <section className="stage">
        <div className="side-curtain side-curtain-left" /><div className="side-curtain side-curtain-right" />
        <div className="stage-inner">
          {error && <div className="notice-banner">⚠ {error}</div>}
          {data?.notice && <div className="notice-banner">⚠ {data.notice}</div>}

          {data ? (
            <>
              <ReelLog data={data} />
              <ComparisonCards data={data} />
              <div className="results-layout">
                <section className="ranking-column">
                  <h2 className="section-title">本系統排名</h2>
                  <div className="ticket-list">
                    {data.results.map((item, index) => <TicketCard key={`${item.url}-${index}`} item={item} index={index} searchQuery={data.searchQuery} />)}
                  </div>
                </section>
                <FilmStrip baseline={data.baseline} />
              </div>
            </>
          ) : (
            <div className="empty-stage">
              <span>READY</span>
              <h2>搜尋之後，銀幕將為你重新排演</h2>
            </div>
          )}
        </div>
      </section>

      {curtain !== 'none' && !reducedMotion && <Curtains key={curtainKey} phase={curtain} step={loadingStep} />}
    </main>
  )
}
