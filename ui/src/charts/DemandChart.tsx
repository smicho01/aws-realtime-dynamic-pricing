import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import type { DemandBar } from './chartData';
import { timeTicks } from './chartData';
import { formatClock } from '../format';

const colors = {
  bar: '#6366f1',
  grid: '#eef0f3',
  axis: '#5f6673',
  hover: '#eef0ff',
};

interface DemandChartProps {
  bars: DemandBar[];
  windowStart: number;
  now: number;
}

interface TooltipContentProps {
  active?: boolean;
  payload?: Array<{ payload: DemandBar }>;
}

function DemandTooltip({ active, payload }: TooltipContentProps) {
  const bar = payload?.[0]?.payload;
  if (!active || !bar) return null;
  return (
    <div className="chart-tooltip">
      <span className="chart-tooltip__time">{formatClock(bar.time)}</span>
      <span className="chart-tooltip__value">Score {bar.score}</span>
      <span className="chart-tooltip__detail">
        {bar.views} views · {bar.carts} carts · {bar.orders} orders
      </span>
    </div>
  );
}

export function DemandChart({ bars, windowStart, now }: DemandChartProps) {
  return (
    <ResponsiveContainer width="100%" height={180}>
      <BarChart data={bars} margin={{ top: 8, right: 88, bottom: 0, left: 0 }} barCategoryGap={2}>
        <CartesianGrid stroke={colors.grid} vertical={false} />
        <XAxis
          dataKey="time"
          type="number"
          scale="time"
          domain={[windowStart - 30_000, now]}
          ticks={timeTicks(windowStart, now)}
          tickFormatter={formatClock}
          tick={{ fill: colors.axis, fontSize: 12 }}
          stroke={colors.grid}
        />
        <YAxis allowDecimals={false} tick={{ fill: colors.axis, fontSize: 12 }} stroke={colors.grid} width={64} />
        <Tooltip content={<DemandTooltip />} cursor={{ fill: colors.hover }} />
        <Bar dataKey="score" fill={colors.bar} radius={[4, 4, 0, 0]} minPointSize={0} isAnimationActive={false} />
      </BarChart>
    </ResponsiveContainer>
  );
}
