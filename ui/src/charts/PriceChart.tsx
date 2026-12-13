import { CartesianGrid, Line, LineChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import type { PricePoint } from './chartData';
import { timeTicks } from './chartData';
import { formatClock, formatPrice, formatTime } from '../format';

const colors = {
  line: '#4f46e5',
  up: '#c2410c',
  down: '#1d4ed8',
  guide: '#9ca3af',
  grid: '#eef0f3',
  axis: '#5f6673',
};

interface PriceChartProps {
  points: PricePoint[];
  basePrice: number;
  windowStart: number;
  now: number;
}

interface DotProps {
  cx?: number;
  cy?: number;
  payload?: PricePoint;
}

function ChangeDot({ cx, cy, payload }: DotProps) {
  if (cx === undefined || cy === undefined || !payload?.direction) return null;
  return <circle cx={cx} cy={cy} r={5} fill={colors[payload.direction]} stroke="#ffffff" strokeWidth={2} />;
}

interface TooltipContentProps {
  active?: boolean;
  payload?: Array<{ payload: PricePoint }>;
}

function PriceTooltip({ active, payload }: TooltipContentProps) {
  const point = payload?.[0]?.payload;
  if (!active || !point) return null;
  return (
    <div className="chart-tooltip">
      <span className="chart-tooltip__time">{formatTime(point.time)}</span>
      <span className="chart-tooltip__value">{formatPrice(point.price)}</span>
    </div>
  );
}

export function PriceChart({ points, basePrice, windowStart, now }: PriceChartProps) {
  const floor = basePrice * 0.9;
  const ceiling = basePrice * 1.3;

  return (
    <ResponsiveContainer width="100%" height={240}>
      <LineChart data={points} margin={{ top: 16, right: 88, bottom: 0, left: 0 }}>
        <CartesianGrid stroke={colors.grid} vertical={false} />
        <XAxis
          dataKey="time"
          type="number"
          scale="time"
          domain={[windowStart, now]}
          ticks={timeTicks(windowStart, now)}
          tickFormatter={formatClock}
          tick={{ fill: colors.axis, fontSize: 12 }}
          stroke={colors.grid}
        />
        <YAxis
          domain={[floor * 0.98, ceiling * 1.02]}
          ticks={[floor, basePrice, ceiling]}
          tickFormatter={(value: number) => formatPrice(value)}
          tick={{ fill: colors.axis, fontSize: 12 }}
          stroke={colors.grid}
          width={64}
        />
        <ReferenceLine y={ceiling} stroke={colors.guide} strokeDasharray="5 5" label={{ value: 'Ceiling 130 %', position: 'right', fill: colors.axis, fontSize: 11 }} />
        <ReferenceLine y={basePrice} stroke={colors.guide} strokeDasharray="2 4" label={{ value: 'Base', position: 'right', fill: colors.axis, fontSize: 11 }} />
        <ReferenceLine y={floor} stroke={colors.guide} strokeDasharray="5 5" label={{ value: 'Floor 90 %', position: 'right', fill: colors.axis, fontSize: 11 }} />
        <Tooltip content={<PriceTooltip />} cursor={{ stroke: colors.guide, strokeWidth: 1 }} />
        <Line
          type="stepAfter"
          dataKey="price"
          stroke={colors.line}
          strokeWidth={2}
          dot={<ChangeDot />}
          activeDot={{ r: 5, stroke: '#ffffff', strokeWidth: 2, fill: colors.line }}
          isAnimationActive={false}
        />
      </LineChart>
    </ResponsiveContainer>
  );
}
