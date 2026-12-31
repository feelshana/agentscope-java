import React from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter, Routes, Route, Navigate, useLocation, useParams } from 'react-router-dom';

import './global.css';
import './workspace-overview.css';

import LoginPage from './pages/LoginPage';
import BiEntryPage from './pages/BiEntryPage';
import AuthBootstrap from './components/AuthBootstrap';
import { getToken, isAdmin } from './api/auth';
import { APP_BASE } from './api/paths';
import AppShell from './components/AppShell';
import SessionGate from './components/SessionGate';
import EditTierGate from './components/EditTierGate';

import ChatPage from './pages/ChatPage';
import OntologyChatPage from './pages/OntologyChatPage';
import WorkspacePage from './pages/WorkspacePage';
const DeploymentPage = React.lazy(() => import('./pages/admin/DeploymentPage'));
import MorePage from './pages/MorePage';
import MobileWorkPage from './pages/MobileWorkPage';
import PublicKnowledgeBasesPage from './pages/PublicKnowledgeBasesPage';
import KnowledgeBaseBrowsePage from './pages/KnowledgeBaseBrowsePage';
import SkillsPage from './pages/configure/SkillsPage';
import SubagentsPage from './pages/configure/SubagentsPage';
import ChannelsPage from './pages/configure/ChannelsPage';
import ToolsPage from './pages/configure/ToolsPage';
import DatasetsPage from './pages/configure/DatasetsPage';
import DataSourcesPage from './pages/configure/DataSourcesPage';
import DatasetGroupPage from './pages/configure/DatasetGroupPage';
import { modelingPath } from './pages/configure/knowledgeWorkspaceRoutes';
import SemanticConfigPage from './pages/configure/SemanticConfigPage';
import ScheduledTasksPage from './pages/configure/ScheduledTasksPage';
import SettingsPage from './pages/configure/SettingsPage';

import ProfilePage from './pages/ProfilePage';
import AppearancePage from './pages/AppearancePage';
import ContributionsPage from './pages/ContributionsPage';
import UserBindingsPage from './pages/UserBindingsPage';
import UsagePage from './pages/UsagePage';

import OverviewPage from './pages/admin/OverviewPage';
import ApprovalsPage from './pages/admin/ApprovalsPage';
import InstancesPage from './pages/admin/InstancesPage';
import AdminChannelsPage from './pages/admin/ChannelsPage';
import ConfigPage from './pages/admin/ConfigPage';
import ModelServicesPage from './pages/admin/ModelServicesPage';
import BiSyncPage from './pages/admin/BiSyncPage';
import TableSyncPage from './pages/admin/TableSyncPage';
import DebugPage from './pages/admin/DebugPage';
import AdminUsagePage from './pages/admin/UsagePage';
import UsersPage from './pages/admin/UsersPage';
import AdminSessionsPage from './pages/admin/SessionsPage';
import AdminConversationHistoryPage from './pages/admin/AdminConversationHistoryPage';
import GlobalAdministratorsPage from './pages/admin/GlobalAdministratorsPage';
import AdminAgentsPage from './pages/admin/AgentsPage';
import AdminAgentDetailPage from './pages/admin/AgentDetailPage';
import AdminChannelDetailPage from './pages/admin/ChannelDetailPage';

const DashboardsPage = React.lazy(() => import('./pages/DashboardsPage'));
const DataEaseDashboardsPage = React.lazy(() => import('./pages/DataEaseDashboardsPage'));
const DataEaseStudioPage = React.lazy(() => import('./pages/DataEaseStudioPage'));
const dashboardPage = <React.Suspense fallback={<div role="status" style={{ padding: 32 }}>正在打开仪表盘…</div>}><DashboardsPage /></React.Suspense>;

function PrivateRoute({ children }: { children: React.ReactElement }) {
  return <SessionGate>{children}</SessionGate>;
}

function LegacyModelingRoute() {
  const { groupId = '' } = useParams();
  const { search, hash, state } = useLocation();
  return <Navigate replace to={{ pathname: modelingPath(groupId), search, hash }} state={state} />;
}

function AdminRoute({ children }: { children: React.ReactElement }) {
  const location = useLocation();
  if (!getToken()) return <Navigate to="/login" replace state={{ from: location }} />;
  if (!isAdmin()) return <Navigate to="/chat" replace />;
  return children;
}

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <AuthBootstrap><BrowserRouter basename={APP_BASE || '/'}>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/bi-entry" element={<BiEntryPage />} />

        <Route path="/dataease-studio" element={<PrivateRoute><React.Suspense fallback={null}><DataEaseStudioPage /></React.Suspense></PrivateRoute>} />
        <Route element={<PrivateRoute><AppShell /></PrivateRoute>}>
          <Route index element={<Navigate to="/chat" replace />} />

          {/* Primary chat surface */}
          <Route path="/chat" element={<ChatPage />} />
          <Route path="/dashboards" element={dashboardPage} />
          <Route path="/dashboards/:dashboardId" element={dashboardPage} />
          <Route path="/dataease-dashboards" element={<React.Suspense fallback={null}><DataEaseDashboardsPage /></React.Suspense>} />

          {/* Isolated ontology MCP agent page */}
          <Route path="/ontology" element={<OntologyChatPage />} />

          {/* Workspace browser (RUN-tier read-only allowed) */}
          <Route path="/workspace" element={<WorkspacePage />} />
          <Route path="/more/deployment" element={<React.Suspense fallback={null}><DeploymentPage /></React.Suspense>} />
          <Route path="/more" element={<MorePage />} />
          <Route path="/more/mobilework" element={<MobileWorkPage />} />

          {/* Configuration pages — EDIT tier only */}
          <Route path="/configure/skills"    element={<EditTierGate><SkillsPage /></EditTierGate>} />
          <Route path="/configure/subagents" element={<EditTierGate><SubagentsPage /></EditTierGate>} />
          <Route path="/configure/channels"  element={<EditTierGate><ChannelsPage /></EditTierGate>} />
          <Route path="/configure/tools"     element={<EditTierGate><ToolsPage /></EditTierGate>} />
          {/* Datasets are per-user data, not agent config — no EDIT-tier gate. */}
          <Route path="/configure/datasets"  element={<DatasetsPage />} />
          <Route path="/configure/datasources" element={<DataSourcesPage />} />
          <Route path="/configure/datasets/:groupId" element={<DatasetGroupPage />}>
            <Route path="table/:datasetId" element={null} />
            <Route path="modeling" element={null} />
          </Route>
          {/* Legacy modeling routes converge into knowledge bases. */}
          <Route path="/configure/modeling" element={<Navigate to="/configure/datasets" replace />} />
          <Route path="/configure/modeling/:groupId" element={<LegacyModelingRoute />} />
          <Route path="/configure/semantic"  element={<SemanticConfigPage />} />
          <Route path="/configure/scheduled-tasks"  element={<ScheduledTasksPage />} />
          <Route path="/configure/settings"  element={<EditTierGate><SettingsPage /></EditTierGate>} />

          {/* User utility pages */}
          <Route path="/profile" element={<ProfilePage />} />
          <Route path="/appearance" element={<AppearancePage />} />
          <Route path="/contributions" element={<ContributionsPage />} />
          <Route path="/bindings" element={<UserBindingsPage />} />
          <Route path="/usage" element={<UsagePage />} />

          {/* Admin pages */}
          <Route path="/admin/overview"        element={<AdminRoute><OverviewPage /></AdminRoute>} />
          <Route path="/admin/instances"       element={<AdminRoute><InstancesPage /></AdminRoute>} />
          <Route path="/admin/sessions"        element={<AdminRoute><AdminSessionsPage /></AdminRoute>} />
          <Route path="/admin/conversation-history" element={<AdminRoute><AdminConversationHistoryPage /></AdminRoute>} />
          <Route path="/admin/administrators"  element={<AdminRoute><GlobalAdministratorsPage /></AdminRoute>} />
          <Route path="/admin/channels"        element={<AdminRoute><AdminChannelsPage /></AdminRoute>} />
          <Route path="/admin/channels/:id"    element={<AdminRoute><AdminChannelDetailPage /></AdminRoute>} />
          <Route path="/admin/agents"          element={<AdminRoute><AdminAgentsPage /></AdminRoute>} />
          <Route path="/admin/agents/:id"      element={<AdminRoute><AdminAgentDetailPage /></AdminRoute>} />
          <Route path="/admin/approvals"       element={<AdminRoute><ApprovalsPage /></AdminRoute>} />
          <Route path="/admin/users"           element={<AdminRoute><UsersPage /></AdminRoute>} />
          <Route path="/admin/usage"           element={<AdminRoute><AdminUsagePage /></AdminRoute>} />
          <Route path="/admin/config"          element={<AdminRoute><ConfigPage /></AdminRoute>} />
          <Route path="/knowledge-bases/:groupId" element={<KnowledgeBaseBrowsePage />} />
          <Route path="/admin/public-knowledge-bases" element={<AdminRoute><PublicKnowledgeBasesPage /></AdminRoute>} />
          <Route path="/admin/models"          element={<AdminRoute><ModelServicesPage /></AdminRoute>} />
          <Route path="/admin/bi-sync"         element={<AdminRoute><TableSyncPage /></AdminRoute>} />
          <Route path="/admin/bi-sync/legacy"  element={<AdminRoute><BiSyncPage /></AdminRoute>} />
          <Route path="/admin/debug"           element={<AdminRoute><DebugPage /></AdminRoute>} />
        </Route>

        <Route path="*" element={<Navigate to="/chat" replace />} />
      </Routes>
    </BrowserRouter></AuthBootstrap>
  </React.StrictMode>,
);
