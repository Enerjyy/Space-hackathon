// Single source of demo phrases for both the UI and the API runner script.
// Order matters: confirmations are sequential (draft-payment then confirm-yes).

export interface DemoInput {
  id: string
  text: string
  note: string
}

export const demoInputs: DemoInput[] = [
  {
    id: 'transactions-july',
    text: 'покажи транзакции за июль по аренде',
    note: 'поиск',
  },
  {
    id: 'spend-november',
    text: 'Сколько я потратил в ноябре?',
    note: 'инфокарта',
  },
  {
    id: 'draft-payment',
    text: 'заплати 193000003 1200 рублей за поставку',
    note: 'драфт + клавиатура подтверждения',
  },
  {
    id: 'confirm-yes',
    text: 'да',
    note: 'исполняет драфт из п.3',
  },
  {
    id: 'forecast',
    text: 'спрогнозируй денежный поток',
    note: 'прогноз денежного потока',
  },
  {
    id: 'explain',
    text: 'почему ты так решил?',
    note: 'объяснимость',
  },
  {
    id: 'nonsense',
    text: 'абракадабра 123',
    note: 'честный «не понял»',
  },
  {
    id: 'too-long',
    text: 'а'.repeat(2500),
    note: 'локальная валидация 400',
  },
  {
    id: 'help',
    text: 'помоги',
    note: 'стартовое меню/клавиатура',
  },
]