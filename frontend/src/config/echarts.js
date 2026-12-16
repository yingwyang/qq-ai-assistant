import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart, PieChart, BarChart } from 'echarts/charts'
import {
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent,
  DataZoomComponent,
  MarkPointComponent,
} from 'echarts/components'
import VChart from 'vue-echarts'

use([
  CanvasRenderer,
  LineChart,
  PieChart,
  BarChart,
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent,
  DataZoomComponent,
  MarkPointComponent,
])

export const chartColors = {
  // 暖砂主题数据色板：陶土主序列 + Claude 数据分类色；暖色/冷色在明暗底下均保留足够辨识度
  primary: '#d97757',
  success: '#25a06b',
  warning: '#e0a514',
  danger: '#e2504f',
  purple: '#8a63d8',
  teal: '#13a5bd',
  gray: '#8b91a0',
  messageTypes: {
    '文本': '#3b7ddd',
    '图片': '#ec7a2c',
    '视频': '#25a06b',
    '文件': '#e0a514',
    '音频': '#8a63d8',
    '语音': '#13a5bd',
    '其他': '#8b91a0',
  },
  ranking: ['#d97757', '#3b7ddd', '#25a06b', '#8a63d8', '#e0a514'],
}

export { VChart }
