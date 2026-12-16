import { ref, nextTick } from 'vue';
import { messageApi } from '../services/api';
import { showToast } from '../components/Toast.vue';

/**
 * 聊天记录标签/关键词搜索。标签无命中时退化为关键词，并说明原因；
 * 跳转只在当前已加载窗口内进行，不伪造历史消息。
 */
export function useChatSearch({ groupId, highlightedMessageId }) {
  const searchOpen = ref(false);
  const searchTag = ref('');
  const searchKeyword = ref('');
  const searchResults = ref([]);
  const searchLoading = ref(false);
  const searchSearched = ref(false);
  const searchFallbackNote = ref('');
  let jumpHighlightTimer = null;

  const runSearch = async () => {
    if (!groupId.value) return;
    if (!searchTag.value && !searchKeyword.value) {
      showToast('请输入关键词', 'warning');
      return;
    }
    searchLoading.value = true;
    searchFallbackNote.value = '';
    try {
      let list = await messageApi.searchMessages({
        groupId: groupId.value,
        tag: searchTag.value,
        keyword: searchKeyword.value,
        limit: 50
      });
      let arr = Array.isArray(list) ? list : (Array.isArray(list?.data) ? list.data : []);
      // 兜底：日报标签存在 group_digest.tags，消息本身可能没有 ai_tags
      if (!arr.length && searchTag.value && !searchKeyword.value) {
        const kwList = await messageApi.searchMessages({
          groupId: groupId.value,
          tag: '',
          keyword: searchTag.value,
          limit: 50
        });
        const kwArr = Array.isArray(kwList) ? kwList : (Array.isArray(kwList?.data) ? kwList.data : []);
        if (kwArr.length) {
          arr = kwArr;
          searchFallbackNote.value = `没有带「${searchTag.value}」标签的消息，已按关键词搜索`;
        }
      }
      searchResults.value = arr;
      searchSearched.value = true;
    } catch (e) {
      showToast(e?.message || '搜索失败', 'error');
      searchResults.value = [];
    } finally {
      searchLoading.value = false;
    }
  };

  /** 点击标签：打开面板并立即按该标签搜索 */
  const openTagSearch = (tag) => {
    searchTag.value = String(tag || '').replace(/^#/, '').trim();
    searchKeyword.value = '';
    searchResults.value = [];
    searchSearched.value = false;
    searchOpen.value = true;
    if (searchTag.value) runSearch();
  };

  const closeSearch = () => {
    searchOpen.value = false;
    searchTag.value = '';
    searchKeyword.value = '';
    searchResults.value = [];
    searchSearched.value = false;
    searchFallbackNote.value = '';
  };

  /** 点击结果：当前已加载则滚动高亮，否则提示先加载历史 */
  const jumpToMessage = async (item) => {
    if (!item?.id) return;
    const el = document.getElementById('msg-' + item.id);
    if (!el) {
      showToast('该消息不在当前加载范围内（可上滑加载更早消息后重试）', 'info');
      return;
    }
    highlightedMessageId.value = item.id;
    await nextTick();
    el.scrollIntoView({ behavior: 'smooth', block: 'center' });
    if (jumpHighlightTimer) clearTimeout(jumpHighlightTimer);
    jumpHighlightTimer = setTimeout(() => {
      if (highlightedMessageId.value === item.id) highlightedMessageId.value = null;
      jumpHighlightTimer = null;
    }, 2500);
  };

  return {
    searchOpen,
    searchTag,
    searchKeyword,
    searchResults,
    searchLoading,
    searchSearched,
    searchFallbackNote,
    runSearch,
    openTagSearch,
    closeSearch,
    jumpToMessage
  };
}
