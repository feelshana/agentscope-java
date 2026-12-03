import { Navigate, useSearchParams } from 'react-router-dom';
import { modelingPath } from './knowledgeWorkspaceRoutes';

/** spec106: business terms live in the 业务规则 tab inside each knowledge base; old links keep working. */
export default function SemanticConfigPage() {
  const [params] = useSearchParams();
  const group = params.get('group');
  return <Navigate to={group ? `${modelingPath(group)}?asset=knowledge` : '/configure/datasets'} replace />;
}
