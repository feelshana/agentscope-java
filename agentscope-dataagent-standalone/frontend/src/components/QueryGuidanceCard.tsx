import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import Icon from './Icon';
import { toast } from './Toast';
import { openKnowledgeWorkspace } from '../pages/configure/knowledgeWorkspaceRoutes';
import {
  dashboardCreateHref,
  formatModelingFeedbackText,
  modelingHandoffLinks,
  type QueryGuidancePayload,
} from '../utils/queryGuidance';

export default function QueryGuidanceCard({
  payload,
  userQuestion,
}: {
  payload: QueryGuidancePayload;
  userQuestion?: string;
}) {
  const navigate = useNavigate();
  const [copied, setCopied] = useState(false);

  if (payload.type === 'dashboard_handoff') {
    const createHref = dashboardCreateHref(payload);
    return (
      <section className="da-guidance-card" aria-label="前往创建仪表盘">
        <div className="da-guidance-head">
          <span className="da-guidance-icon" aria-hidden="true">
            <Icon name="chart" size="sm" />
          </span>
          <div className="da-guidance-title-wrap">
            <strong>{payload.title}</strong>
            <span>独立「仪表盘」工作台支持多图表整页布局、自动核查与发布共享</span>
          </div>
          {payload.groupName && <span className="da-guidance-badge" title={payload.groupName}>{payload.groupName}</span>}
        </div>
        {payload.highlights && payload.highlights.length > 0 && (
          <ul className="da-guidance-tags" aria-label="建议看板板块">
            {payload.highlights.map(item => <li key={item}>{item}</li>)}
          </ul>
        )}
        <div className="da-guidance-actions">
          <button
            type="button"
            className="da-btn da-btn-primary da-btn-sm"
            onClick={() => navigate(createHref)}
          >
            前往创建仪表盘
            <Icon name="chevron" size="sm" />
          </button>
          <button
            type="button"
            className="da-btn da-btn-sm"
            onClick={() => navigate('/dashboards')}
          >
            查看已有看板
          </button>
        </div>
      </section>
    );
  }

  const links = modelingHandoffLinks(payload);
  const openWorkspaceLink = (href: string) => {
    if (!openKnowledgeWorkspace(href)) {
      navigate(href);
    }
  };

  const copyFeedback = async () => {
    const text = formatModelingFeedbackText(payload, userQuestion);
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      toast('已复制问题说明，可发送给知识库管理员维护发布。');
      window.setTimeout(() => setCopied(false), 2000);
    } catch {
      toast('复制失败，请手动选中文字复制。');
    }
  };

  return (
    <section className="da-guidance-card is-modeling" aria-label="口径与业务规则维护引导">
      <div className="da-guidance-head">
        <span className="da-guidance-icon" aria-hidden="true">
          <Icon name={payload.target === 'calibers' ? 'list' : 'model'} size="sm" />
        </span>
        <div className="da-guidance-title-wrap">
          <strong>
            {payload.canManage
              ? payload.target === 'calibers' ? '需核对或补充知识库「口径」配置' : '需核对或补充知识库「业务规则」'
              : '当前口径或取值需由知识库管理员补充'}
          </strong>
          <span>{payload.issueSummary}</span>
        </div>
        {payload.groupName && <span className="da-guidance-badge" title={payload.groupName}>{payload.groupName}</span>}
      </div>
      {!payload.canManage && (
        <p className="da-guidance-note">
          当前账号拥有该知识库的问数权限；口径清单与业务规则由知识库管理员维护并发布后生效。
        </p>
      )}
      <div className="da-guidance-actions">
        {links ? (
          <>
            <button
              type="button"
              className="da-btn da-btn-primary da-btn-sm"
              onClick={() => openWorkspaceLink(links.primaryHref)}
            >
              {links.primaryLabel}
              <span aria-hidden="true">↗</span>
            </button>
            <button
              type="button"
              className="da-btn da-btn-sm"
              onClick={() => openWorkspaceLink(links.chatHref)}
            >
              <Icon name="chat" size="sm" />
              {links.chatLabel}
              <span aria-hidden="true">↗</span>
            </button>
          </>
        ) : (
          <button
            type="button"
            className="da-btn da-btn-sm"
            onClick={() => void copyFeedback()}
          >
            <Icon name={copied ? 'check' : 'copy'} size="sm" />
            {copied ? '已复制问题说明' : '复制问题说明发给管理员'}
          </button>
        )}
      </div>
    </section>
  );
}
