import React from 'react';
import { isLoadFailure } from '../utils/staleVersion';

/** A page whose file did not arrive says so, instead of leaving the window empty. Other errors pass through. */
export default class LoadFailure extends React.Component<{ children: React.ReactNode }, { error: unknown }> {
  state: { error: unknown } = { error: null };
  static getDerivedStateFromError(error: unknown) { return { error }; }
  render() {
    const { error } = this.state;
    if (error === null) return this.props.children;
    if (!isLoadFailure(error)) throw error;
    return (
      <div role="alert" style={{ display: 'grid', placeContent: 'center', justifyItems: 'center', gap: 12, minHeight: '100vh' }}>
        <span>页面没有加载出来，可能是网络断了或刚更新了版本。</span>
        <button type="button" className="da-btn da-btn-primary" onClick={() => window.location.reload()}>重新加载</button>
      </div>
    );
  }
}
