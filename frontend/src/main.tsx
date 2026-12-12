import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles/tokens.css'
import './styles/base.css'
import './styles/layout.css'
import './styles/components.css'
import './styles/liquid-glass.css'
import App from './App.tsx'
import { GlassToastProvider } from './components/liquid-glass/glass-toast.tsx'
import { ErrorBoundary } from './components/ui/ErrorBoundary.tsx'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ErrorBoundary>
      <GlassToastProvider>
        <App />
      </GlassToastProvider>
    </ErrorBoundary>
  </StrictMode>,
)
