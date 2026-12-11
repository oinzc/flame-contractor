import { Component, type ErrorInfo, type ReactNode } from 'react'

interface ErrorBoundaryProps {
  children: ReactNode
  onDismiss?: () => void
}

interface ErrorBoundaryState {
  error: Error | null
}

export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { error: null }

  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return { error }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('UI ErrorBoundary caught an error:', error, info.componentStack)
  }

  private handleReset = () => {
    this.setState({ error: null })
  }

  private handleDismiss = () => {
    this.setState({ error: null })
    this.props.onDismiss?.()
  }

  render() {
    if (!this.state.error) {
      return this.props.children
    }

    const detail = this.state.error.message || '页面渲染发生未预期异常'
    return (
      <div className="fc-alert is-error" role="alert" style={{ margin: '16px 24px' }}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: '8px' }}>
          <strong>界面加载异常</strong>
          <span>{detail}</span>
          <div style={{ display: 'flex', gap: '8px', flexWrap: 'wrap' }}>
            <button type="button" className="fc-btn fc-btn-ghost fc-btn-sm" onClick={this.handleReset}>
              重试渲染
            </button>
            {this.props.onDismiss ? (
              <button type="button" className="fc-btn fc-btn-ghost fc-btn-sm" onClick={this.handleDismiss}>
                关闭面板
              </button>
            ) : (
              <button
                type="button"
                className="fc-btn fc-btn-ghost fc-btn-sm"
                onClick={() => window.location.reload()}
              >
                刷新页面
              </button>
            )}
          </div>
        </div>
      </div>
    )
  }
}
