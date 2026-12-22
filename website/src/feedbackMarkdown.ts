export type FeedbackInlineNode =
  | { type: 'text'; text: string }
  | { type: 'bold'; children: FeedbackInlineNode[] }
  | { type: 'italic'; children: FeedbackInlineNode[] }
  | { type: 'code'; text: string }
  | { type: 'link'; label: string; url: string }

export type FeedbackMarkdownBlock =
  | { type: 'heading'; level: number; inlines: FeedbackInlineNode[] }
  | { type: 'paragraph'; inlines: FeedbackInlineNode[] }
  | { type: 'bullet'; inlines: FeedbackInlineNode[] }
  | { type: 'ordered'; marker: string; inlines: FeedbackInlineNode[] }
  | { type: 'quote'; lines: FeedbackInlineNode[][] }
  | { type: 'codeblock'; code: string }
  | { type: 'divider' }

const MAX_INLINE_NESTING_DEPTH = 4
export const MAX_MARKDOWN_PARSE_LENGTH = 24_000

const TRUNCATED_LINK_TAIL_RE = /\[([^\[\]\n]+)\]\(https?:\/\/[^\s)]*…?\s*$/
const TRAILING_TRUNCATED_MARKERS_RE = /\*\*|__|`/g

function isSpaceOrTab(ch: string | undefined): boolean {
  return ch === ' ' || ch === '\t'
}

function skipLeadingSpaces(line: string, maxSpaces: number): number {
  let i = 0
  const limit = Math.min(line.length, maxSpaces)
  while (i < limit && line[i] === ' ') i += 1
  return i
}

function parseCodeFenceLine(line: string): { length: number; info: string } | null {
  let i = skipLeadingSpaces(line, 3)
  const start = i
  while (i < line.length && line[i] === '`') i += 1
  const length = i - start
  if (length < 3) return null
  return { length, info: line.slice(i).trim() }
}

function isDividerLine(line: string): boolean {
  let i = skipLeadingSpaces(line, 3)
  if (i >= line.length) return false
  const marker = line[i]
  if (marker !== '-' && marker !== '*' && marker !== '_') return false
  let count = 0
  while (i < line.length && line[i] === marker) {
    count += 1
    i += 1
  }
  if (count < 3) return false
  return line.slice(i).trim().length === 0
}

function parseHeadingLine(line: string): { level: number; content: string } | null {
  let i = skipLeadingSpaces(line, 3)
  const hashStart = i
  while (i < line.length && line[i] === '#' && i - hashStart < 6) i += 1
  const level = i - hashStart
  if (level === 0 || !isSpaceOrTab(line[i])) return null
  while (i < line.length && isSpaceOrTab(line[i])) i += 1
  let end = line.length
  while (end > i && /\s/.test(line[end - 1])) end -= 1
  if (end <= i) return null
  let hashTail = end
  while (hashTail > i && line[hashTail - 1] === '#') hashTail -= 1
  if (hashTail < end && (hashTail === i || isSpaceOrTab(line[hashTail - 1]))) {
    end = hashTail
    while (end > i && /\s/.test(line[end - 1])) end -= 1
  }
  if (end <= i) return null
  return { level, content: line.slice(i, end) }
}

function parseQuoteLine(line: string): string | null {
  let i = skipLeadingSpaces(line, 3)
  if (i >= line.length || line[i] !== '>') return null
  i += 1
  if (isSpaceOrTab(line[i])) i += 1
  return line.slice(i).trim()
}

function parseBulletListLine(line: string): string | null {
  let i = skipLeadingSpaces(line, 4)
  if (i >= line.length) return null
  const marker = line[i]
  if (marker !== '-' && marker !== '*' && marker !== '•') return null
  i += 1
  if (!isSpaceOrTab(line[i])) return null
  const content = line.slice(i + 1).trim()
  return content || null
}

function parseOrderedListLine(line: string): { marker: string; content: string } | null {
  let i = skipLeadingSpaces(line, 4)
  const digitStart = i
  while (i < line.length && line[i] >= '0' && line[i] <= '9') i += 1
  if (i === digitStart || line[i] !== '.') return null
  const marker = line.slice(digitStart, i + 1)
  i += 1
  if (!isSpaceOrTab(line[i])) return null
  const content = line.slice(i + 1).trim()
  if (!content) return null
  return { marker, content }
}

export function sanitizeFeedbackLinkUrl(rawUrl: string): string | null {
  const trimmed = rawUrl.trim()
  if (!trimmed) return null
  const lower = trimmed.toLowerCase()
  if (lower.startsWith('https://') || lower.startsWith('http://')) {
    return trimmed
  }
  return null
}

function findClosingMarker(text: string, marker: string, startIndex: number, limit: number): number {
  let cursor = startIndex
  let inCode = false
  while (cursor <= limit - 2) {
    const ch = text[cursor]
    if (ch === '`') {
      inCode = !inCode
      cursor += 1
      continue
    }
    if (!inCode && text.startsWith(marker, cursor)) {
      return cursor
    }
    cursor += 1
  }
  return -1
}

function findClosingSingleStar(text: string, startIndex: number, limit: number): number {
  let cursor = startIndex
  while (cursor < limit) {
    if (text[cursor] === '*') {
      const prev = text[cursor - 1]
      const nextIsStar = cursor + 1 < limit && text[cursor + 1] === '*'
      if (!/\s/.test(prev) && !nextIsStar) {
        return cursor
      }
    }
    cursor += 1
  }
  return -1
}

function buildLinkParenCloseMap(text: string): Int32Array {
  const n = text.length
  const closeMap = new Int32Array(n).fill(-1)
  const stack: number[] = []
  for (let k = 0; k < n; k += 1) {
    const ch = text[k]
    if (ch === '\n' || /\s/.test(ch)) {
      stack.length = 0
    } else if (ch === '(') {
      stack.push(k)
    } else if (ch === ')' && stack.length > 0) {
      closeMap[stack.pop()!] = k
    }
  }
  return closeMap
}

export function flattenInlineNodes(nodes: ReadonlyArray<FeedbackInlineNode>): string {
  let out = ''
  for (const node of nodes) {
    switch (node.type) {
      case 'text':
      case 'code':
        out += node.text
        break
      case 'bold':
      case 'italic':
        out += flattenInlineNodes(node.children)
        break
      case 'link':
        out += node.label
        break
    }
  }
  return out
}

export function parseFeedbackInlines(text: string, depth = 0): FeedbackInlineNode[] {
  if (!text) return []
  if (depth >= MAX_INLINE_NESTING_DEPTH) return [{ type: 'text', text }]

  const nodes: FeedbackInlineNode[] = []
  let plain = ''
  const flushPlain = () => {
    if (plain) {
      nodes.push({ type: 'text', text: plain })
      plain = ''
    }
  }

  let i = 0
  const n = text.length
  let nextNewline = -1
  let nextRightBracket = -1
  let nextOpenBracket = -1
  let matchingCloseParen: Int32Array | null = null
  let matchingCloseParenComputed = false
  let noCodeUntil = -1
  let noDoubleStarUntil = -1
  let noDoubleUnderscoreUntil = -1
  let noSingleStarUntil = -1

  const ensureMatchingCloseParen = (): Int32Array | null => {
    if (!matchingCloseParenComputed) {
      matchingCloseParenComputed = true
      if (text.includes('](')) {
        matchingCloseParen = buildLinkParenCloseMap(text)
      }
    }
    return matchingCloseParen
  }

  const currentLineEnd = (pos: number): number => {
    if (nextNewline <= pos) {
      const found = text.indexOf('\n', pos + 1)
      nextNewline = found < 0 ? n : found
    }
    return nextNewline
  }

  while (i < n) {
    const ch = text[i]

    if (ch === '`' && i >= noCodeUntil) {
      const lineEnd = currentLineEnd(i)
      const close = text.indexOf('`', i + 1)
      if (close < 0 || close >= lineEnd) {
        noCodeUntil = lineEnd
      } else if (close > i + 1) {
        flushPlain()
        nodes.push({ type: 'code', text: text.slice(i + 1, close) })
        i = close + 1
        continue
      }
    }

    if ((ch === '*' && text[i + 1] === '*') || (ch === '_' && text[i + 1] === '_')) {
      const isStar = ch === '*'
      const blockedUntil = isStar ? noDoubleStarUntil : noDoubleUnderscoreUntil
      if (i >= blockedUntil) {
        const lineEnd = currentLineEnd(i)
        const marker = isStar ? '**' : '__'
        const close = findClosingMarker(text, marker, i + 2, lineEnd)
        if (close < 0) {
          if (isStar) noDoubleStarUntil = lineEnd
          else noDoubleUnderscoreUntil = lineEnd
        } else if (close > i + 2) {
          const inner = text.slice(i + 2, close)
          if (inner.trim()) {
            flushPlain()
            nodes.push({ type: 'bold', children: parseFeedbackInlines(inner, depth + 1) })
            i = close + 2
            continue
          }
        }
      }
    }

    if (ch === '[') {
      const lineEnd = currentLineEnd(i)
      if (nextRightBracket <= i) {
        const found = text.indexOf(']', i + 1)
        nextRightBracket = found < 0 ? n : found
      }
      if (nextOpenBracket <= i) {
        const found = text.indexOf('[', i + 1)
        nextOpenBracket = found < 0 ? n : found
      }
      if (
        nextRightBracket > i + 1 &&
        nextRightBracket < lineEnd &&
        nextRightBracket < nextOpenBracket &&
        nextRightBracket + 1 < lineEnd &&
        text[nextRightBracket + 1] === '('
      ) {
        const closeMap = ensureMatchingCloseParen()
        const closeParen = closeMap ? closeMap[nextRightBracket + 1] : -1
        if (closeParen > nextRightBracket + 2 && closeParen < lineEnd) {
          const labelRaw = text.slice(i + 1, nextRightBracket)
          const urlRaw = text.slice(nextRightBracket + 2, closeParen).trim()
          if (urlRaw) {
            flushPlain()
            const safeUrl = sanitizeFeedbackLinkUrl(urlRaw)
            const cleanLabel =
              flattenInlineNodes(parseFeedbackInlines(labelRaw, depth + 1)).trim() || labelRaw
            if (safeUrl) {
              nodes.push({ type: 'link', label: cleanLabel, url: safeUrl })
            } else {
              nodes.push({ type: 'text', text: cleanLabel })
            }
            i = closeParen + 1
            continue
          }
        }
      }
    }

    if (ch === '*' && i >= noSingleStarUntil && i + 1 < n && text[i + 1] !== '*' && !/\s/.test(text[i + 1])) {
      const lineEnd = currentLineEnd(i)
      const close = findClosingSingleStar(text, i + 1, lineEnd)
      if (close < 0) {
        noSingleStarUntil = lineEnd
      } else if (close > i + 1) {
        const inner = text.slice(i + 1, close)
        if (inner.trim()) {
          flushPlain()
          nodes.push({ type: 'italic', children: parseFeedbackInlines(inner, depth + 1) })
          i = close + 1
          continue
        }
      }
    }

    plain += ch
    i += 1
  }

  flushPlain()
  return nodes
}

export function parseFeedbackMarkdown(raw: string): FeedbackMarkdownBlock[] {
  const normalized = raw.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  if (!normalized.trim()) return []

  if (normalized.length > MAX_MARKDOWN_PARSE_LENGTH) {
    return normalized
      .split('\n\n')
      .map((chunk) => chunk.trim())
      .filter(Boolean)
      .map((chunk) => ({ type: 'paragraph' as const, inlines: [{ type: 'text' as const, text: chunk }] }))
  }

  const lines = normalized.split('\n')
  const blocks: FeedbackMarkdownBlock[] = []
  const paragraphBuf: string[] = []

  const flushParagraph = () => {
    if (!paragraphBuf.length) return
    const joined = paragraphBuf.join('\n').trim()
    paragraphBuf.length = 0
    if (joined) {
      blocks.push({ type: 'paragraph', inlines: parseFeedbackInlines(joined) })
    }
  }

  let idx = 0
  while (idx < lines.length) {
    const line = lines[idx]
    if (!line.trim()) {
      flushParagraph()
      idx += 1
      continue
    }

    const openFence = parseCodeFenceLine(line)
    if (openFence) {
      flushParagraph()
      const codeLines: string[] = []
      idx += 1
      while (idx < lines.length) {
        const closeFence = parseCodeFenceLine(lines[idx])
        if (closeFence && closeFence.length >= openFence.length && !closeFence.info) {
          idx += 1
          break
        }
        codeLines.push(lines[idx])
        idx += 1
      }
      const code = codeLines.join('\n').replace(/\s+$/, '')
      if (code) blocks.push({ type: 'codeblock', code })
      continue
    }

    if (isDividerLine(line)) {
      flushParagraph()
      blocks.push({ type: 'divider' })
      idx += 1
      continue
    }

    const heading = parseHeadingLine(line)
    if (heading) {
      flushParagraph()
      blocks.push({
        type: 'heading',
        level: heading.level,
        inlines: parseFeedbackInlines(heading.content),
      })
      idx += 1
      continue
    }

    if (parseQuoteLine(line) !== null) {
      flushParagraph()
      const quoteLines: FeedbackInlineNode[][] = []
      while (idx < lines.length) {
        const qText = parseQuoteLine(lines[idx])
        if (qText === null) break
        if (qText) quoteLines.push(parseFeedbackInlines(qText))
        idx += 1
      }
      if (quoteLines.length) blocks.push({ type: 'quote', lines: quoteLines })
      continue
    }

    const bulletText = parseBulletListLine(line)
    if (bulletText) {
      flushParagraph()
      blocks.push({ type: 'bullet', inlines: parseFeedbackInlines(bulletText) })
      idx += 1
      continue
    }

    const ordered = parseOrderedListLine(line)
    if (ordered) {
      flushParagraph()
      blocks.push({
        type: 'ordered',
        marker: ordered.marker,
        inlines: parseFeedbackInlines(ordered.content),
      })
      idx += 1
      continue
    }

    paragraphBuf.push(line)
    idx += 1
  }

  flushParagraph()
  return blocks
}

export function stripMarkdownForPreview(raw: string, maxLength?: number): string {
  const previewBudget =
    maxLength && maxLength > 0
      ? Math.min(Math.max(maxLength * 16, 2_048), MAX_MARKDOWN_PARSE_LENGTH)
      : MAX_MARKDOWN_PARSE_LENGTH
  const trimmedRaw = raw.trim()
  const bounded =
    trimmedRaw.length > previewBudget ? `${trimmedRaw.slice(0, previewBudget)}…` : trimmedRaw
  const prepared = bounded.replace(TRUNCATED_LINK_TAIL_RE, (_match, label: string) => {
    const clean = label.trim()
    return clean ? `${clean}…` : ''
  })
  const blocks = parseFeedbackMarkdown(prepared)
  let base: string
  if (!blocks.length) {
    base = prepared.replace(/\s+/g, ' ').trim()
  } else {
    const parts: string[] = []
    for (const block of blocks) {
      let text = ''
      switch (block.type) {
        case 'heading':
        case 'paragraph':
        case 'bullet':
          text = flattenInlineNodes(block.inlines)
          break
        case 'ordered':
          text = `${block.marker} ${flattenInlineNodes(block.inlines)}`
          break
        case 'quote':
          text = block.lines.map((l) => flattenInlineNodes(l)).join(' ')
          break
        case 'codeblock':
          text = block.code
          break
        case 'divider':
          text = ''
          break
      }
      const cleaned = text.replace(/\s+/g, ' ').trim()
      if (cleaned) parts.push(cleaned)
    }
    base = parts.join(' ')
  }
  const cleaned = base
    .replace(TRAILING_TRUNCATED_MARKERS_RE, '')
    .replace(/\s+/g, ' ')
    .trim()
  if (!maxLength || maxLength <= 0 || cleaned.length <= maxLength) {
    return cleaned
  }
  return `${cleaned.slice(0, maxLength).trimEnd()}…`
}

function appendInlineDom(parent: HTMLElement, nodes: ReadonlyArray<FeedbackInlineNode>): void {
  for (const node of nodes) {
    switch (node.type) {
      case 'text':
        parent.appendChild(document.createTextNode(node.text))
        break
      case 'bold': {
        const strong = document.createElement('strong')
        appendInlineDom(strong, node.children)
        parent.appendChild(strong)
        break
      }
      case 'italic': {
        const em = document.createElement('em')
        appendInlineDom(em, node.children)
        parent.appendChild(em)
        break
      }
      case 'code': {
        const code = document.createElement('code')
        code.className = 'fb-md-code'
        code.textContent = node.text
        parent.appendChild(code)
        break
      }
      case 'link': {
        const a = document.createElement('a')
        a.className = 'fb-md-link'
        a.href = node.url
        a.target = '_blank'
        a.rel = 'noopener noreferrer'
        a.textContent = node.label
        parent.appendChild(a)
        break
      }
    }
  }
}

export function renderFeedbackMarkdownDom(container: HTMLElement, raw: string): void {
  const blocks = parseFeedbackMarkdown(raw)
  for (const block of blocks) {
    switch (block.type) {
      case 'heading': {
        const h = document.createElement('div')
        h.className = block.level <= 2 ? 'fb-md-h2' : 'fb-md-h3'
        h.setAttribute('role', 'heading')
        h.setAttribute('aria-level', String(Math.min(6, block.level + 2)))
        appendInlineDom(h, block.inlines)
        container.appendChild(h)
        break
      }
      case 'paragraph': {
        const p = document.createElement('p')
        p.className = 'fb-md-p'
        appendInlineDom(p, block.inlines)
        container.appendChild(p)
        break
      }
      case 'bullet': {
        const row = document.createElement('div')
        row.className = 'fb-md-li'
        const marker = document.createElement('span')
        marker.className = 'fb-md-li-marker'
        marker.setAttribute('aria-hidden', 'true')
        marker.textContent = '•'
        const text = document.createElement('span')
        text.className = 'fb-md-li-text'
        appendInlineDom(text, block.inlines)
        row.append(marker, text)
        container.appendChild(row)
        break
      }
      case 'ordered': {
        const row = document.createElement('div')
        row.className = 'fb-md-li'
        const marker = document.createElement('span')
        marker.className = 'fb-md-li-marker is-ordered'
        marker.textContent = block.marker
        const text = document.createElement('span')
        text.className = 'fb-md-li-text'
        appendInlineDom(text, block.inlines)
        row.append(marker, text)
        container.appendChild(row)
        break
      }
      case 'quote': {
        const quote = document.createElement('blockquote')
        quote.className = 'fb-md-quote'
        for (const line of block.lines) {
          const p = document.createElement('p')
          p.className = 'fb-md-quote-line'
          appendInlineDom(p, line)
          quote.appendChild(p)
        }
        container.appendChild(quote)
        break
      }
      case 'codeblock': {
        const pre = document.createElement('pre')
        pre.className = 'fb-md-pre'
        const code = document.createElement('code')
        code.textContent = block.code
        pre.appendChild(code)
        container.appendChild(pre)
        break
      }
      case 'divider': {
        const hr = document.createElement('hr')
        hr.className = 'fb-md-hr'
        container.appendChild(hr)
        break
      }
    }
  }
}
