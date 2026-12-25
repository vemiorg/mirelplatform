import { Badge, Button, Card, CardContent, CardHeader, CardTitle } from '@mirel/ui'
import { Workflow } from 'lucide-react'
import { Link } from 'react-router-dom'
import { workflowSections, type WorkflowSection } from '../workflowSections'

export function WorkflowComingSoonPage({ section }: { section: WorkflowSection }) {
  return (
    <div className="max-w-3xl space-y-6">
      <header className="space-y-3">
        <div className="flex flex-wrap items-center gap-3">
          <Workflow className="size-6 text-primary" aria-hidden="true" />
          <h1 className="text-3xl font-semibold tracking-tight text-foreground">{section.title}</h1>
          <Badge variant="neutral">開発中</Badge>
        </div>
        <p className="text-muted-foreground">{section.description}</p>
      </header>

      <Card>
        <CardHeader>
          <CardTitle>ご利用について</CardTitle>
        </CardHeader>
        <CardContent className="space-y-4">
          <p className="text-sm text-muted-foreground">
            この機能は現在開発中のため、まだご利用いただけません。
          </p>
          <nav aria-label="業務ワークフローの関連ページ" className="flex flex-wrap gap-2">
            {workflowSections.filter(({ path }) => path !== section.path).map(({ path, title }) => (
              <Button key={path} variant="outline" asChild>
                <Link to={path}>{title}</Link>
              </Button>
            ))}
          </nav>
        </CardContent>
      </Card>

      <div className="flex flex-wrap gap-2">
        <Button asChild><Link to="/home">ホームへ戻る</Link></Button>
        <Button variant="outline" asChild><Link to="/products">製品ラインナップ</Link></Button>
      </div>
    </div>
  )
}
